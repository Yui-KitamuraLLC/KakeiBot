package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.selections.SelectMenu;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.exceptions.PermissionException;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.callbacks.IModalCallback;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.utils.FileUpload;

import pro.eng.yui.app.kakeibot.data.remote.GoogleSheets;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore;
import pro.eng.yui.app.kakeibot.data.local.DiscordUsers;
import pro.eng.yui.app.kakeibot.data.local.PlanStore;
import pro.eng.yui.app.kakeibot.data.local.ReceiptChannel;
import pro.eng.yui.app.kakeibot.data.local.SpreadsheetConfig;
import pro.eng.yui.app.kakeibot.domain.model.SpreadsheetId;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;
import pro.eng.yui.app.kakeibot.domain.model.JournalEntry;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Type;
import pro.eng.yui.app.kakeibot.domain.model.Plan;
import pro.eng.yui.app.kakeibot.discord.TransactionForm.AccountChoice;

public final class KakeiInteractions extends ListenerAdapter {
    private static final String OPEN_SPREADSHEET = "kakei:config:spreadsheet";
    private static final String SAVE_SPREADSHEET = "kakei:config:spreadsheet:save";
    private static final String START_SPREADSHEET = "kakei:sheet:start:";
    private static final String CANCEL_SPREADSHEET = "kakei:sheet:cancel:";
    private static final String OPEN_USERS = "kakei:config:users";
    private static final String EDIT_USERS = "kakei:config:users:edit";
    private static final String SAVE_USERS = "kakei:config:users:save";
    private static final String ADD_ACCOUNT = "kakei:config:accounts:add";
    private static final String ADD_CATEGORY = "kakei:config:categories:add";
    private static final String ACCOUNT_PAGE = "kakei:page:";
    private static final String SPREADSHEET_INPUT = "spreadsheet";
    private static final String ADMIN_ONLY = "設定を開けるのは管理者だけです。";
    private static final String USER_NOT_ALLOWED = "家計ぼっとの利用が許可されていません。";
    // Discord requires the initial response within three seconds, including the callback request.
    private static final long INTERACTION_LOAD_TIMEOUT_MILLIS = 2600;

    private final String administratorId;
    private final DiscordUsers allowedUsers;
    private final SpreadsheetConfig spreadsheet;
    private final GoogleSheets googleSheets;
    private final JournalStore journal;
    private final JournalInteractions journalInteractions;
    private final ReceiptInteractions receipts;
    private final ReceiptChannel receiptChannel;
    private final SpreadsheetLink spreadsheetLink;
    private final PlanInteractions plans;
    private final PlanAlertConfig planAlertConfig;
    private String cachedMasterId;
    private Instant masterExpiresAt = Instant.EPOCH;
    private CompletableFuture<List<MasterAccount>> master;

    public KakeiInteractions(String administratorId, DiscordUsers allowedUsers,
                             SpreadsheetConfig spreadsheet, GoogleSheets googleSheets, JournalStore journal,
                             PlanStore planStore, ReceiptChannel receiptChannel) {
        this.administratorId = administratorId;
        this.allowedUsers = allowedUsers;
        this.spreadsheet = spreadsheet;
        this.googleSheets = googleSheets;
        this.journal = journal;
        this.journalInteractions = new JournalInteractions(spreadsheet, googleSheets, journal, planStore);
        this.receiptChannel = receiptChannel;
        this.receipts = new ReceiptInteractions(this::mayUse, receiptChannel::matches,
                this::registerReceipt);
        this.spreadsheetLink = new SpreadsheetLink(spreadsheet, googleSheets);
        this.plans = new PlanInteractions(planStore, spreadsheet, googleSheets);
        this.planAlertConfig = new PlanAlertConfig(planStore, this::mayUse);
    }

    public ListenerAdapter receipts() {
        return receipts;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!KakeiCommands.NAME.equals(event.getName())) {
            return;
        }
        String command = event.getSubcommandName();
        if ("plan".equals(event.getSubcommandGroup()) && mayUse(event.getUser().getId())) {
            String error = validateDates(null, event.getOption("period"));
            if (error == null) {
                error = validatePlan(event);
            }
            if (error == null && "add".equals(command)) {
                Plan.Type type = "in".equals(event.getOption("type").getAsString()) ? Plan.Type.IN : Plan.Type.OUT;
                openPlanAdd(event, type);
            } else if (error == null) {
                plans.command(event);
            } else {
                event.reply(error).queue();
            }
            return;
        }
        Type transaction = TransactionForm.commandType(command);
        if (event.getSubcommandGroup() == null && transaction != null) {
            if (mayUse(event.getUser().getId())) {
                openTransaction(event, transaction);
            } else {
                event.reply(USER_NOT_ALLOWED).setEphemeral(true).queue();
            }
            return;
        }
        if (event.getSubcommandGroup() == null && ("view".equals(command) || "fix".equals(command))) {
            if (!mayUse(event.getUser().getId())) {
                event.reply("家計ぼっとの利用が許可されていません。").setEphemeral(true).queue();
            } else if ("view".equals(command)) {
                journalInteractions.view(event);
            } else {
                journalInteractions.fix(event);
            }
            return;
        }
        if ("config".equals(event.getSubcommandName()) && administratorId.equals(event.getUser().getId())) {
            OptionMapping section = event.getOption("section");
            OptionMapping receipt = event.getOption("receipt");
            if (receipt != null) {
                if (section == null) {
                    configureReceiptChannel(event, receipt);
                } else {
                    event.reply("section と receipt は別々に指定してください。").setEphemeral(true).queue();
                }
                return;
            }
            if (section == null) {
                event.reply("設定項目を選んでください。")
                        .addComponents(ActionRow.of(Button.primary(OPEN_SPREADSHEET, "スプレッドシート"),
                                Button.secondary(ADD_ACCOUNT, "口座を追加"),
                                Button.secondary(ADD_CATEGORY, "科目を追加"),
                                Button.secondary(OPEN_USERS, "利用者")),
                                ActionRow.of(Button.secondary(JournalInteractions.OPENING, "開始残高"),
                                        Button.secondary(PlanAlertConfig.OPEN, "期限通知")))
                        .queue();
                return;
            }
            switch (section.getAsString()) {
                case "accounts" -> {
                    openMasterForm(event, true);
                    return;
                }
                case "users" -> {
                    showUsers(event);
                    return;
                }
                case "opening" -> {
                    journalInteractions.opening(event);
                    return;
                }
                case "categories" -> {
                    openMasterForm(event, false);
                    return;
                }
                case "alerts" -> {
                    planAlertConfig.open(event);
                    return;
                }
                default -> {}
            }
            if (KakeiCommands.SPREADSHEET_SECTION.equals(section.getAsString())) {
                openSpreadsheet(event);
                return;
            }
        }
        event.reply(response(event)).queue();
    }

    private void configureReceiptChannel(SlashCommandInteractionEvent event, OptionMapping option) {
        var guild = event.getGuild();
        var channel = guild == null ? null : guild.getTextChannelById(option.getAsChannel().getId());
        if (channel == null || !channel.canTalk() || !guild.getSelfMember().hasPermission(channel, Permission.MESSAGE_HISTORY)) {
            event.reply("Bot がメッセージを閲覧・送信できる、このサーバーのテキストチャンネルを選んでください。")
                    .setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue(hook -> Thread.startVirtualThread(() -> {
            try {
                receiptChannel.save(channel.getId());
                hook.editOriginal("レシート受付チャンネルを " + channel.getAsMention() + " に設定しました。")
                        .setAllowedMentions(List.of()).queue();
            } catch (IOException failure) {
                hook.editOriginal("レシート受付チャンネルを保存できませんでした。").queue();
            }
        }));
    }

    private void openTransaction(SlashCommandInteractionEvent event, Type type) {
        String link = event.getOption("receipt", "", option -> option.getAsString().strip());
        String messageId;
        try {
            String guild = event.isFromGuild() ? event.getGuild().getId() : "@me";
            messageId = link.isEmpty() ? "" : receiptMessageId(link, guild, event.getChannel().getId());
        } catch (IllegalArgumentException failure) {
            event.reply(failure.getMessage()).setEphemeral(true).queue();
            return;
        }
        openTransaction(event, type, messageId);
    }

    private <T extends IModalCallback & IReplyCallback> void openTransaction(T event, Type type, String receiptMessage) {
        openTransaction(event, type, TransactionForm.openId(type, receiptMessage), receiptMessage, false, AccountPages.FIRST);
    }

    private <T extends IModalCallback & IReplyCallback> void openTransaction(
            T event, Type type, String sourceAction, String receiptMessage, boolean receiptPost, AccountPages pages) {
        String retry = AccountPages.FIRST.equals(pages) ? sourceAction : pages.buttonId(sourceAction);
        openRegistrationPrompt(event, true, retry, (book, master) -> {
            if (master.isEmpty()) {
                throw new IllegalArgumentException("科目マスタを読み込めませんでした。連携先を確認してください。");
            }
            String modalId = receiptPost ? ReceiptInteractions.modalId(sourceAction, book)
                    : TransactionForm.modalId(type, book, receiptMessage);
            return accountPrompt(sourceAction, TransactionForm.accountChoices(type, master), pages,
                    fields -> TransactionForm.create(type, modalId, !receiptMessage.isEmpty(), fields));
        });
    }

    static RegistrationPrompt accountPrompt(String sourceAction, List<AccountChoice> fields, AccountPages pages,
                                            Function<List<AccountChoice>, Modal> createForm) {
        int limit = SelectMenu.OPTIONS_MAX_AMOUNT;
        if (fields.stream().noneMatch(field -> field.choices().size() > limit)) {
            return RegistrationPrompt.form(createForm.apply(fields));
        }
        List<AccountChoice> visible = new ArrayList<>();
        List<Button> previous = new ArrayList<>();
        List<Button> next = new ArrayList<>();
        List<String> previews = new ArrayList<>();
        for (int index = 0; index < fields.size(); index++) {
            AccountChoice field = fields.get(index);
            int count = field.choices().size();
            int lastPage = Math.max(0, (count - 1) / limit);
            int current = Math.min(pages.at(index), lastPage);
            int start = current * limit;
            int end = Math.min(start + limit, count);
            var choices = field.choices().subList(start, end);
            visible.add(field.withChoices(choices));
            if (lastPage == 0 || pages.open()) {
                continue;
            }
            if (current > 0) {
                previous.add(Button.secondary(pages.with(index, current - 1).buttonId(sourceAction), "前の" + field.title()));
            }
            if (current < lastPage) {
                next.add(Button.secondary(pages.with(index, current + 1).buttonId(sourceAction), "次の" + field.title()));
            }
            String range = field.title() + " " + (start + 1) + "〜" + end + "件目（全" + count + "件）";
            String names = choices.stream().map(account -> bounded(account.name(), 34)).collect(Collectors.joining("、"));
            previews.add(range + "\n" + names);
        }
        if (pages.open()) {
            return RegistrationPrompt.form(createForm.apply(visible));
        }
        previous.add(Button.primary(new AccountPages(pages.first(), pages.second(), true).buttonId(sourceAction),
                "この範囲のフォームを開く"));
        previous.addAll(next);
        return new RegistrationPrompt(null, String.join("\n\n", previews), previous);
    }

    private static String bounded(String name, int limit) {
        if (name.length() <= limit) {
            return name;
        }
        int end = limit - 1;
        if (Character.isHighSurrogate(name.charAt(end - 1))) {
            end--;
        }
        return name.substring(0, end) + "…";
    }

    record AccountPages(int first, int second, boolean open) {
        static final AccountPages FIRST = new AccountPages(0, 0, false);

        int at(int index) {
            return index == 0 ? first : second;
        }

        AccountPages with(int index, int page) {
            return index == 0 ? new AccountPages(page, second, false) : new AccountPages(first, page, false);
        }

        String buttonId(String sourceAction) {
            return ACCOUNT_PAGE + Integer.toString(first, 36) + ":" + Integer.toString(second, 36) + ":"
                    + (open ? "1:" : "0:") + sourceAction;
        }
    }

    private <T extends IModalCallback & IReplyCallback> void openPlanAdd(T event, Plan.Type type) {
        openRegistrationForm(event, type == Plan.Type.IN, PlanInteractions.OPEN_ADD_IN,
                (book, accounts) -> PlanInteractions.addForm(type, book, accounts));
    }

    private <T extends IModalCallback & IReplyCallback> void openRegistrationForm(
            T event, boolean needsMaster, String buttonId, BiFunction<String, List<MasterAccount>, Modal> createForm) {
        openRegistrationPrompt(event, needsMaster, buttonId,
                (book, accounts) -> RegistrationPrompt.form(createForm.apply(book, accounts)));
    }

    record RegistrationPrompt(Modal modal, String text, List<Button> buttons) {
        static RegistrationPrompt form(Modal modal) {
            return new RegistrationPrompt(modal, "", List.of());
        }
    }

    private <T extends IModalCallback & IReplyCallback> void openRegistrationPrompt(
            T event, boolean needsMaster, String buttonId,
            BiFunction<String, List<MasterAccount>, RegistrationPrompt> createPrompt) {
        String book;
        try {
            book = spreadsheet.currentId();
        } catch (IOException failure) {
            event.reply("保存済みのスプレッドシート設定を読み込めませんでした。").setEphemeral(true).queue();
            return;
        }
        if (book.isEmpty()) {
            event.reply("先にスプレッドシートの連携先を設定してください。").setEphemeral(true).queue();
            return;
        }
        var accounts = needsMaster ? masterAccounts(book) : CompletableFuture.completedFuture(List.<MasterAccount>of());
        var prompt = accounts.thenApply(master -> createPrompt.apply(book, master));
        prompt.copy().completeOnTimeout(null, INTERACTION_LOAD_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .whenComplete((ready, failure) -> {
                    if (failure != null) {
                        event.reply(registrationFormError(failure)).setEphemeral(true).queue();
                    } else if (ready != null) {
                        if (ready.modal() != null) {
                            event.replyModal(ready.modal()).queue();
                        } else {
                            event.reply(ready.text()).addComponents(ActionRow.of(ready.buttons()))
                                    .setAllowedMentions(List.of()).setEphemeral(true).queue();
                        }
                    } else {
                        event.deferReply(true).queue(hook -> prompt.whenComplete((loaded, loadFailure) -> {
                            if (loadFailure != null) {
                                hook.editOriginal(registrationFormError(loadFailure)).queue();
                            } else if (loaded.modal() == null) {
                                hook.editOriginal(loaded.text()).setComponents(ActionRow.of(loaded.buttons()))
                                        .setAllowedMentions(List.of()).queue();
                            } else {
                                var button = Button.primary(buttonId, "登録フォームを開く");
                                hook.editOriginal("入力候補を読み込みました。")
                                        .setComponents(ActionRow.of(button)).queue();
                            }
                        }));
                    }
                });
    }

    private static String registrationFormError(Throwable failure) {
        Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
        return cause instanceof IllegalArgumentException ? cause.getMessage() : "登録フォームを開けませんでした。";
    }

    private void submitTransaction(ModalInteractionEvent event, Type type) {
        String userId = event.getUser().getId();
        if (!mayUse(userId)) {
            event.reply(USER_NOT_ALLOWED).setEphemeral(true).queue();
            return;
        }
        String formId = event.getModalId();
        String receiptMessage = TransactionForm.receiptMessage(formId);
        JournalSubmission request;
        try {
            String guild = event.isFromGuild() ? event.getGuild().getId() : "@me";
            String receiptLink = receiptMessage.isEmpty() ? "" : receiptLinkPrefix(guild, event.getChannel().getId()) + receiptMessage;
            request = TransactionForm.submission(event, type, receiptLink);
        } catch (DateTimeParseException failure) {
            event.reply("日付は YYYY-MM-DD 形式で指定してください。").setEphemeral(true).queue();
            return;
        } catch (IllegalArgumentException failure) {
            event.reply(failure.getMessage()).setEphemeral(true).queue();
            return;
        }
        event.deferReply(false).queue(hook -> Thread.startVirtualThread(() -> {
            String error = receiptMessage.isEmpty() ? null : verifyReceipt(event.getMessageChannel(), receiptMessage);
            String response = error == null ? registerTransaction(userId, request, false,
                    id -> formId.equals(TransactionForm.modalId(type, id, receiptMessage))).message() : error;
            hook.editOriginal(response).setAllowedMentions(List.of()).queue();
        }));
    }

    static String receiptMessageId(String link, String guildId, String channelId) {
        String prefix = receiptLinkPrefix(guildId, channelId);
        String messageId = link.startsWith(prefix) ? link.substring(prefix.length()) : "";
        try {
            if (messageId.matches("[1-9][0-9]{0,19}") && Long.parseUnsignedLong(messageId) != 0) {
                return messageId;
            }
        } catch (NumberFormatException invalid) {
            // Reject IDs that cannot be represented as a Discord snowflake.
        }
        throw new IllegalArgumentException("同じチャンネルの投稿の「メッセージリンクをコピー」で取得したリンクを指定してください。");
    }

    private static String receiptLinkPrefix(String guildId, String channelId) {
        return "https://discord.com/channels/" + guildId + "/" + channelId + "/";
    }

    private static String verifyReceipt(MessageChannel channel, String messageId) {
        if (messageId.isEmpty()) {
            return null;
        }
        try {
            var message = channel.retrieveMessageById(messageId).submit().get(10, TimeUnit.SECONDS);
            if (message.getAuthor().isBot() || message.isWebhookMessage()) {
                return "レシート画像は利用者が投稿したメッセージを指定してください。";
            }
            return null;
        } catch (PermissionException | ExecutionException | TimeoutException failure) {
            return "レシートの元投稿を確認できませんでした。メッセージリンクと Bot の閲覧権限を確認してください。";
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return "レシートの元投稿の確認が中断されました。";
        }
    }

    private ReceiptInteractions.RegistrationResult registerReceipt(String userId, JournalSubmission request, String bookKey) {
        return registerTransaction(userId, request, bookKey.isEmpty(),
                id -> bookKey.isEmpty() || bookKey.equals(TransactionForm.bookKey(id)));
    }

    private ReceiptInteractions.RegistrationResult registerTransaction(String userId, JournalSubmission request,
                                                                        boolean resolveNames, Predicate<String> matchesBook) {
        try {
            String id = spreadsheet.currentId();
            if (id.isEmpty()) {
                return failedRegistration("先にスプレッドシートの連携先を設定してください。");
            }
            if (!matchesBook.test(id)) {
                return failedRegistration("連携先が変わりました。登録フォームを開き直してください。");
            }
            if (resolveNames) {
                request = receiptAccountIds(request, googleSheets.readMaster(id));
            }
            JournalStore.Registration registration;
            try {
                registration = journal.registerWithAccounts(id, userId, request, "Discord");
            } catch (JournalStore.ReportConflict conflict) {
                return failedRegistration(conflict.getMessage());
            } catch (IOException failure) {
                registration = journal.registerWithAccounts(id, userId, request, "Discord");
            }
            return new ReceiptInteractions.RegistrationResult(true, registrationMessage(registration.entry(), registration.accounts()));
        } catch (IllegalArgumentException failure) {
            return failedRegistration(failure.getMessage());
        } catch (JournalStore.OperationConflict failure) {
            return failedRegistration("同じ Discord の操作ですでに別の仕訳が登録されています。");
        } catch (JournalStore.ReportConflict failure) {
            return failedRegistration(failure.getMessage());
        } catch (IOException | RuntimeException failure) {
            return failedRegistration("登録結果を確認できませんでした。連携先の仕訳帳と Bot の編集権限を確認してください。");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return failedRegistration("記帳処理が中断されました。もう一度送る前に仕訳帳を確認してください。");
        }
    }

    private static ReceiptInteractions.RegistrationResult failedRegistration(String message) {
        return new ReceiptInteractions.RegistrationResult(false, message);
    }

    static JournalSubmission receiptAccountIds(JournalSubmission request, List<MasterAccount> accounts) {
        String category = receiptAccountId(accounts, request.category(), transactionMasterKinds("out", "category"), "費目");
        String from = receiptAccountId(accounts, request.from(), transactionMasterKinds("out", "from"), "支払元");
        return new JournalSubmission(request.operationId(), request.type(), request.date(), request.amount(),
                category, from, request.to(), request.counterparty(), request.memo(), request.receiptUrl());
    }

    private static String receiptAccountId(List<MasterAccount> accounts, String value,
                                           Predicate<MasterAccount.Kind> allowed, String label) {
        var candidates = accounts.stream().filter(account -> account.enabled() && allowed.test(account.kind())).toList();
        if (candidates.stream().anyMatch(account -> account.id().equals(value))) {
            return value;
        }
        var matches = candidates.stream().filter(account -> account.name().equals(value)).toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException(label + "に有効な名前または科目IDを指定してください。同名の場合は科目IDを使ってください。");
        }
        return matches.getFirst().id();
    }

    static UUID discordOperationId(String interactionId) {
        return UUID.nameUUIDFromBytes(("kakeibot:discord:" + interactionId).getBytes(StandardCharsets.UTF_8));
    }

    static String registrationMessage(JournalEntry entry, List<MasterAccount> accounts) {
        return "記帳しました **" + entry.id() + "**\n"
                + "取引日 " + entry.date() + " / 金額 "
                + NumberFormat.getIntegerInstance(Locale.JAPAN).format(entry.amount()) + " 円\n"
                + "借方 " + accountName(accounts, entry.debit()) + " / 貸方 " + accountName(accounts, entry.credit())
                + (entry.memo().isEmpty() ? "" : "\nメモ " + entry.memo());
    }

    private static String accountName(List<MasterAccount> accounts, String id) {
        return accounts.stream().filter(account -> account.id().equals(id))
                .map(MasterAccount::name).findFirst().orElse("科目名不明");
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String action = event.getComponentId();
        if (action.startsWith(ACCOUNT_PAGE)) {
            String[] parts = action.substring(ACCOUNT_PAGE.length()).split(":", 4);
            if (parts.length != 4 || !parts[0].matches("[0-9a-z]{1,6}") || !parts[1].matches("[0-9a-z]{1,6}")
                    || !parts[2].matches("[01]")) {
                event.reply("フォームを開き直してください。").setEphemeral(true).queue();
                return;
            }
            var pages = new AccountPages(Integer.parseInt(parts[0], 36), Integer.parseInt(parts[1], 36), "1".equals(parts[2]));
            if (JournalInteractions.isCorrectionEdit(parts[3])) {
                journalInteractions.correctionButton(event, parts[3], pages, mayUse(event.getUser().getId()));
            } else {
                openTransactionButton(event, parts[3], pages);
            }
            return;
        }
        if (ReceiptInteractions.isReceiptAction(action)) {
            openTransactionButton(event, action, AccountPages.FIRST);
            return;
        }
        if (PlanInteractions.OPEN_ADD_IN.equals(action)) {
            if (mayUse(event.getUser().getId())) {
                openPlanAdd(event, Plan.Type.IN);
            } else {
                event.reply(USER_NOT_ALLOWED).setEphemeral(true).queue();
            }
            return;
        }
        Type transaction = TransactionForm.actionType(action);
        String receiptMessage = TransactionForm.receiptMessage(action);
        if (transaction != null && action.equals(TransactionForm.openId(transaction, receiptMessage))) {
            if (mayUse(event.getUser().getId())) {
                openTransaction(event, transaction, receiptMessage);
            } else {
                event.reply(USER_NOT_ALLOWED).setEphemeral(true).queue();
            }
            return;
        }
        if (action.startsWith(PlanInteractions.OPEN_EDIT)) {
            if (mayUse(event.getUser().getId())) {
                plans.openEdit(event);
            } else {
                event.reply("家計ぼっとの利用が許可されていません。").setEphemeral(true).queue();
            }
            return;
        }
        if (action.startsWith(PlanInteractions.REMOVE) || action.startsWith(PlanInteractions.CANCEL)) {
            if (mayUse(event.getUser().getId())) {
                plans.remove(event);
            } else {
                event.reply("家計ぼっとの利用が許可されていません。").setEphemeral(true).queue();
            }
            return;
        }
        if (JournalInteractions.handles(action)) {
            journalInteractions.button(event, mayUse(event.getUser().getId()), administratorId.equals(event.getUser().getId()));
            return;
        }
        boolean start = action.startsWith(START_SPREADSHEET);
        boolean cancel = action.startsWith(CANCEL_SPREADSHEET);
        if (!start && !cancel && !Set.of(OPEN_SPREADSHEET, OPEN_USERS, EDIT_USERS, ADD_ACCOUNT, ADD_CATEGORY,
                PlanAlertConfig.OPEN).contains(action)) {
            return;
        }
        if (!administratorId.equals(event.getUser().getId())) {
            event.reply(ADMIN_ONLY).queue();
            return;
        }
        if (start || cancel) {
            String token = action.substring((start ? START_SPREADSHEET : CANCEL_SPREADSHEET).length());
            event.deferEdit().queue(hook -> Thread.startVirtualThread(() -> {
                String result = spreadsheetLink.choose(token, start);
                if (start) {
                    invalidateMaster();
                }
                hook.editOriginal(result).setComponents(List.of()).queue();
            }));
        } else if (OPEN_USERS.equals(action)) {
            showUsers(event);
        } else if (EDIT_USERS.equals(action)) {
            openUsers(event);
        } else if (OPEN_SPREADSHEET.equals(action)) {
            openSpreadsheet(event);
        } else if (PlanAlertConfig.OPEN.equals(action)) {
            planAlertConfig.open(event);
        } else {
            openMasterForm(event, ADD_ACCOUNT.equals(action));
        }
    }

    private void openTransactionButton(ButtonInteractionEvent event, String sourceAction, AccountPages pages) {
        String user = event.getUser().getId();
        if (ReceiptInteractions.isReceiptAction(sourceAction)) {
            String buttonId = ReceiptInteractions.buttonId(sourceAction);
            String message = receipts.sourceMessageId(buttonId, user, event.getChannel().getId());
            if (message == null) {
                event.reply(ReceiptInteractions.NOT_ALLOWED).setEphemeral(true).queue();
                return;
            }
            String action = sourceAction.equals(event.getComponentId()) && !event.getMessage().isEphemeral()
                    ? ReceiptInteractions.withPrompt(buttonId, event.getMessageIdLong()) : sourceAction;
            openTransaction(event, Type.OUT, action, message, true, pages);
            return;
        }
        String message = TransactionForm.receiptMessage(sourceAction);
        Type type = TransactionForm.actionType(sourceAction);
        if (type == null || !sourceAction.equals(TransactionForm.openId(type, message))) {
            event.reply("取引の登録フォームを開き直してください。").setEphemeral(true).queue();
        } else if (!mayUse(user)) {
            event.reply(USER_NOT_ALLOWED).setEphemeral(true).queue();
        } else {
            openTransaction(event, type, sourceAction, message, false, pages);
        }
    }

    private void showUsers(IReplyCallback event) {
        var ids = allowedUsers.stream().filter(id -> !administratorId.equals(id)).sorted().toList();
        String users = ids.isEmpty() ? "登録なし" : String.join("\n", ids);
        var reply = event.reply("許可済みの利用者（管理者を除く）"
                + (users.length() <= 1900 ? "\n" + users : "を添付しました。")).setEphemeral(true)
                .addComponents(ActionRow.of(Button.secondary(EDIT_USERS, "許可・解除")));
        if (users.length() > 1900) {
            reply.addFiles(FileUpload.fromData(users.getBytes(StandardCharsets.UTF_8), "users.txt"));
        }
        reply.queue();
    }

    private void openUsers(ButtonInteractionEvent event) {
        TextInput id = TextInput.create("user", TextInputStyle.SHORT).setMaxLength(20).build();
        TextInput action = TextInput.create("action", TextInputStyle.SHORT).setMaxLength(2).build();
        event.replyModal(Modal.create(SAVE_USERS, "Discord の利用者設定")
                .addComponents(Label.of("Discord ユーザーID", id), Label.of("操作（許可・解除）", action)).build()).queue();
    }

    private void saveUsers(ModalInteractionEvent event) {
        var userInput = event.getValue("user");
        var actionInput = event.getValue("action");
        String id = userInput == null ? "" : userInput.getAsString().strip();
        String action = actionInput == null ? "" : actionInput.getAsString().strip();
        if (administratorId.equals(id) || !Set.of("許可", "解除").contains(action)) {
            event.reply("管理者以外の利用者と、操作（許可・解除）を指定してください。").setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue(hook -> Thread.startVirtualThread(() -> {
            String result;
            try {
                allowedUsers.update(id, "許可".equals(action));
                result = "利用者 " + id + " の設定を更新しました。";
            } catch (IllegalArgumentException failure) {
                result = failure.getMessage();
            } catch (IOException failure) {
                result = "利用者の設定を保存できませんでした。";
            }
            hook.editOriginal(result).setAllowedMentions(List.of()).queue();
        }));
    }

    private void openMasterForm(IModalCallback interaction, boolean account) {
        TextInput name = TextInput.create("name", TextInputStyle.SHORT).setMaxLength(80).build();
        TextInput kind = TextInput.create("kind", TextInputStyle.SHORT).setMaxLength(20).build();
        String kindLabel = account ? "区分（現金・預金・カード未払金・借入金）" : "区分（費目・収入科目）";
        Modal modal = Modal.create(account ? ADD_ACCOUNT : ADD_CATEGORY, account ? "口座を追加" : "科目を追加")
                .addComponents(Label.of(account ? "口座名" : "科目名", name), Label.of(kindLabel, kind))
                .build();
        interaction.replyModal(modal).queue();
    }

    private <T extends IModalCallback & IReplyCallback> void openSpreadsheet(T interaction) {
        String currentId;
        try {
            currentId = spreadsheet.currentId();
        } catch (IOException failure) {
            interaction.reply("保存済みのスプレッドシート設定を読み込めませんでした。").queue();
            return;
        }
        TextInput.Builder input = TextInput.create(SPREADSHEET_INPUT, TextInputStyle.SHORT)
                .setRequired(true)
                .setMaxLength(1000);
        if (!currentId.isEmpty()) {
            input.setValue(currentId);
        }
        Modal modal = Modal.create(SAVE_SPREADSHEET, "スプレッドシート設定")
                .addComponents(Label.of("Google スプレッドシートの URL または ID", input.build()))
                .build();
        interaction.replyModal(modal).queue();
    }

    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        String action = event.getModalId();
        if (action.startsWith(PlanInteractions.ADD)) {
            if (mayUse(event.getUser().getId())) {
                plans.add(event);
            } else {
                event.reply(USER_NOT_ALLOWED).setEphemeral(true).queue();
            }
            return;
        }
        Type transaction = TransactionForm.actionType(action);
        if (transaction != null) {
            submitTransaction(event, transaction);
            return;
        }
        if (action.startsWith(PlanInteractions.EDIT)) {
            if (mayUse(event.getUser().getId())) {
                plans.edit(event);
            } else {
                event.reply("家計ぼっとの利用が許可されていません。").setEphemeral(true).queue();
            }
            return;
        }
        if (JournalInteractions.handles(action)) {
            journalInteractions.modal(event, mayUse(event.getUser().getId()), administratorId.equals(event.getUser().getId()));
            return;
        }
        if (!Set.of(SAVE_SPREADSHEET, SAVE_USERS, ADD_ACCOUNT, ADD_CATEGORY, PlanAlertConfig.SAVE).contains(action)) {
            return;
        }
        if (!administratorId.equals(event.getUser().getId())) {
            event.reply(ADMIN_ONLY).queue();
            return;
        }
        if (PlanAlertConfig.SAVE.equals(action)) {
            planAlertConfig.save(event);
            return;
        }
        if (SAVE_USERS.equals(action)) {
            saveUsers(event);
            return;
        }
        if (!SAVE_SPREADSHEET.equals(action)) {
            addMasterEntry(event, ADD_ACCOUNT.equals(action));
            return;
        }
        String id;
        try {
            var input = event.getValue(SPREADSHEET_INPUT);
            id = SpreadsheetId.parse(input == null ? "" : input.getAsString());
        } catch (IllegalArgumentException failure) {
            event.reply("Google スプレッドシートの共有 URL または ID を入力してください。").queue();
            return;
        }
        event.deferReply(false).queue(hook -> Thread.startVirtualThread(() -> {
            SpreadsheetLink.Response result = spreadsheetLink.select(id);
            var reply = hook.editOriginal(result.message());
            if (result.setupToken() != null) {
                reply.setComponents(ActionRow.of(
                        Button.success(START_SPREADSHEET + result.setupToken(), "新しく始める"),
                        Button.secondary(CANCEL_SPREADSHEET + result.setupToken(), "キャンセル")));
            }
            reply.queue();
        }));
    }

    private void addMasterEntry(ModalInteractionEvent event, boolean account) {
        var nameInput = event.getValue("name");
        var kindInput = event.getValue("kind");
        String name = nameInput == null ? "" : nameInput.getAsString().strip();
        MasterAccount.Kind kind;
        try {
            kind = MasterAccount.Kind.parse(kindInput == null ? "" : kindInput.getAsString());
            if (name.isBlank() || name.length() > 80 || name.chars().anyMatch(Character::isISOControl)
                    || kind.isAccount() != account) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException invalid) {
            event.reply("名前と、画面に表示されている区分のいずれかを入力してください。").queue();
            return;
        }
        event.deferReply(false).queue(hook -> Thread.startVirtualThread(
                () -> hook.editOriginal(saveMasterEntry(name, kind)).queue()));
    }

    private String saveMasterEntry(String name, MasterAccount.Kind kind) {
        try {
            String id = spreadsheet.currentId();
            if (id.isEmpty()) {
                return "先にスプレッドシートの連携先を設定してください。";
            }
            if (!googleSheets.addMasterAccount(id, name, kind)) {
                return "同じ名前の項目が科目マスタにあります。";
            }
            invalidateMaster();
            return "科目マスタに追加しました。";
        } catch (IOException failure) {
            return "科目マスタを更新できませんでした。Bot の編集権限とシート保護の設定を確認してください。";
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return "科目マスタの更新が中断されました。";
        }
    }

    private synchronized void invalidateMaster() {
        master = null;
    }

    @Override
    public void onCommandAutoCompleteInteraction(CommandAutoCompleteInteractionEvent event) {
        if (!KakeiCommands.NAME.equals(event.getName())) {
            return;
        }
        String userId = event.getUser().getId();
        if (!mayUse(userId)) {
            event.replyChoices(List.of()).queue();
            return;
        }
        String filter = event.getFocusedOption().getValue().strip().toLowerCase(Locale.ROOT);
        boolean planType = "plan".equals(event.getSubcommandGroup())
                && "type".equals(event.getFocusedOption().getName());
        if (planType) {
            event.replyChoices(KakeiCommands.PLAN_TYPES.stream()
                    .filter(choice -> choice.getName().contains(filter) || choice.getAsString().contains(filter))
                    .toList()).queue();
        }
        String id;
        try {
            id = spreadsheet.currentId();
        } catch (IOException failure) {
            id = "";
        }
        if (id.isEmpty()) {
            if (!planType) {
                event.replyChoices(List.of()).queue();
            }
            return;
        }
        CompletableFuture<List<MasterAccount>> masterLoad = masterAccounts(id);
        if (planType) {
            return;
        }
        Predicate<MasterAccount.Kind> applicable = masterKinds(event);
        boolean journalCategory = event.getSubcommandGroup() == null && "view".equals(event.getSubcommandName())
                && "category".equals(event.getFocusedOption().getName());
        masterLoad.handle((accounts, failure) -> failure == null ? accounts : List.<MasterAccount>of())
                .completeOnTimeout(List.of(), INTERACTION_LOAD_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .thenAccept(accounts -> event.replyChoices(accounts.stream()
                        .filter(entry -> journalCategory || entry.enabled() && applicable.test(entry.kind()))
                        .filter(entry -> entry.name().toLowerCase(Locale.ROOT).contains(filter)
                                || journalCategory && entry.id().toLowerCase(Locale.ROOT).contains(filter))
                        .limit(25).map(entry -> new Command.Choice(entry.name(), entry.id())).toList()).queue());
    }

    private synchronized CompletableFuture<List<MasterAccount>> masterAccounts(String id) {
        Instant now = Instant.now();
        if (master == null || !id.equals(cachedMasterId)
                || master.isDone() && (master.isCompletedExceptionally() || master.getNow(List.of()).isEmpty()
                        || !now.isBefore(masterExpiresAt))) {
            cachedMasterId = id;
            masterExpiresAt = now.plusSeconds(30);
            master = CompletableFuture.supplyAsync(() -> {
                try {
                    return googleSheets.readMaster(id);
                } catch (IOException failure) {
                    return List.of();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    return List.of();
                }
            }, Thread::startVirtualThread);
        }
        return master;
    }

    private static Predicate<MasterAccount.Kind> masterKinds(CommandAutoCompleteInteractionEvent event) {
        String command = event.getSubcommandName();
        String option = event.getFocusedOption().getName();
        if ("plan".equals(event.getSubcommandGroup())) {
            OptionMapping type = event.getOption("type");
            return kind -> type != null && "in".equals(type.getAsString()) && kind == MasterAccount.Kind.INCOME;
        }
        return transactionMasterKinds(command, option);
    }

    private static Predicate<MasterAccount.Kind> transactionMasterKinds(String command, String option) {
        return switch (command == null ? "" : command) {
            case "out" -> "category".equals(option) ? kind -> kind == MasterAccount.Kind.EXPENSE
                    : kind -> kind == MasterAccount.Kind.CASH || kind == MasterAccount.Kind.DEPOSIT
                            || kind == MasterAccount.Kind.CARD;
            case "in" -> "category".equals(option) ? kind -> kind == MasterAccount.Kind.INCOME
                    : kind -> kind == MasterAccount.Kind.CASH || kind == MasterAccount.Kind.DEPOSIT;
            case "move" -> MasterAccount.Kind::isAccount;
            default -> kind -> false;
        };
    }

    private String response(SlashCommandInteractionEvent event) {
        String userId = event.getUser().getId();
        if (!mayUse(userId)) {
            return "家計ぼっとの利用が許可されていません。";
        }
        String command = event.getSubcommandName();
        if ("config".equals(command) && !administratorId.equals(userId)) {
            return ADMIN_ONLY;
        }

        String error = validateDates(event.getOption("date"), event.getOption("period"));
        if (error != null) {
            return error;
        }
        return "家計ぼっとは起動中です。この操作の処理は準備中です。";
    }

    public boolean mayUse(String id) {
        return administratorId.equals(id) || allowedUsers.contains(id);
    }

    private static String validateDates(OptionMapping date, OptionMapping period) {
        if (date != null) {
            try {
                parseDate(date.getAsString());
            } catch (DateTimeParseException failure) {
                return "日付は YYYY-MM-DD 形式で指定してください。";
            }
        }
        if (period != null) {
            String[] dates = period.getAsString().split("[〜～]", -1);
            try {
                if (dates.length == 2) {
                    if (parseDate(dates[0]).isAfter(parseDate(dates[1]))) {
                        return "終了日は開始日以降を指定してください。";
                    }
                    return null;
                }
            } catch (DateTimeParseException failure) {
                // Use the same guidance for malformed ranges and invalid dates.
            }
            return "期間は YYYY-MM-DD〜YYYY-MM-DD 形式で指定してください。";
        }
        return null;
    }

    static LocalDate parseDate(String value) {
        String date = value.strip();
        if (!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw new DateTimeParseException("Invalid date format", date, 0);
        }
        return LocalDate.parse(date);
    }

    private static String validatePlan(SlashCommandInteractionEvent event) {
        OptionMapping type = event.getOption("type");
        String direction = type == null ? "" : type.getAsString();
        if (!direction.equals("in") && !direction.equals("out")) {
            return "予定の種別を指定してください。";
        }
        boolean incoming = direction.equals("in");
        boolean category = event.getOption("category") != null;
        if ("list".equals(event.getSubcommandName())
                && (incoming ? event.getOption("state") != null : category)) {
            return "収入科目は入金予定、支払状態は支払予定の絞り込みに使えます。";
        }
        if ("status".equals(event.getSubcommandName()) && incoming) {
            return "支払状態を変更できるのは支払予定だけです。";
        }
        return null;
    }
}
