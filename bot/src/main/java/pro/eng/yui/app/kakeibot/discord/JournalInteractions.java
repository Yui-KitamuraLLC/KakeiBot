package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.callbacks.IModalCallback;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.utils.FileUpload;

import pro.eng.yui.app.kakeibot.data.local.PlanStore;
import pro.eng.yui.app.kakeibot.data.local.SpreadsheetConfig;
import pro.eng.yui.app.kakeibot.data.remote.GoogleSheets;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore.Correction;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore.CorrectionTarget;
import pro.eng.yui.app.kakeibot.domain.model.JournalEntry;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Type;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;
import pro.eng.yui.app.kakeibot.discord.KakeiInteractions.AccountPages;
import pro.eng.yui.app.kakeibot.discord.TransactionForm.AccountChoice;

final class JournalInteractions {
    private static final String PREFIX = "kakei:journal:";
    private static final String PERIOD = PREFIX + "period:";
    private static final String FIX = PREFIX + "fix:";
    private static final String CORRECTION_EDIT = FIX + "edit:";
    static final String OPENING = PREFIX + "opening";
    private static final String CLEAR_MEMO = "（削除）";
    private static final String EXPIRED = "この確認画面は期限切れです。コマンドから開き直してください。";
    private static final String UNAVAILABLE = "仕訳帳を確認できません。連携先の設定と Bot の権限を確認してください。";
    private static final String LOADING_REPORT = "帳票を作成しています。";
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final SpreadsheetConfig spreadsheet;
    private final GoogleSheets sheets;
    private final JournalStore journal;
    private final PlanStore plans;
    private final ConcurrentHashMap<String, Pending> pending = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PeriodView> periodViews = new ConcurrentHashMap<>();

    JournalInteractions(SpreadsheetConfig spreadsheet, GoogleSheets sheets, JournalStore journal, PlanStore plans) {
        this.spreadsheet = spreadsheet;
        this.sheets = sheets;
        this.journal = journal;
        this.plans = plans;
    }

    static boolean handles(String id) {
        return id.startsWith(PREFIX);
    }

    static boolean isCorrectionEdit(String id) {
        return id.startsWith(CORRECTION_EDIT);
    }

    void view(SlashCommandInteractionEvent event) {
        String value = event.getOption("period", "", option -> option.getAsString().strip());
        String category = event.getOption("category", "", option -> option.getAsString().strip());
        boolean listing = KakeiCommands.JOURNAL_VIEW.equals(event.getOption("type", "", option -> option.getAsString()))
                || !category.isEmpty();
        var options = new ViewOptions(listing, category);
        if (value.isEmpty()) {
            String suffix = listing ? storePeriodView(event.getUser().getId(), options) : "";
            event.reply("帳票の期間を選んでください。")
                    .addComponents(ActionRow.of(Button.secondary(PERIOD + "today" + suffix, "今日"),
                            Button.primary(PERIOD + "month" + suffix, "今月"),
                            Button.secondary(PERIOD + "last" + suffix, "先月"),
                            Button.secondary(PERIOD + "week" + suffix, "直近7日"),
                            Button.secondary(PERIOD + "custom" + suffix, "日付を指定")))
                    .queue();
            return;
        }
        try {
            String[] dates = value.split("[〜～]", -1);
            if (dates.length != 2) {
                throw new IllegalArgumentException("期間は YYYY-MM-DD〜YYYY-MM-DD で指定できます。");
            }
            var period = Period.parse(dates[0], dates[1], LocalDate.now(JST));
            event.deferReply().queue(hook -> Thread.startVirtualThread(() -> showView(hook, period, options)));
        } catch (IllegalArgumentException failure) {
            event.reply(failure.getMessage()).setEphemeral(true).queue();
        }
    }

    void fix(SlashCommandInteractionEvent event) {
        String id = event.getOption("id", "", option -> option.getAsString().strip().toUpperCase(Locale.ROOT));
        String user = event.getUser().getId();
        event.deferReply(true).queue(hook -> Thread.startVirtualThread(() -> {
            try {
                String book = linked();
                CorrectionTarget target = journal.inspect(book, id);
                var accounts = sheets.readMaster(book);
                String token = store(user, book, target, null, null, null, accounts);
                hook.editOriginal("取引 " + id + "\n" + details(target.entry(), accounts))
                        .setAllowedMentions(List.of())
                        .setComponents(ActionRow.of(Button.primary(CORRECTION_EDIT + token, "訂正する"),
                                Button.danger(FIX + "cancel:" + token, "取消を確定"),
                                Button.secondary(FIX + "close:" + token, "閉じる"))).queue();
            } catch (IOException | RuntimeException failure) {
                respond(hook, message(failure));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                respond(hook, UNAVAILABLE);
            }
        }));
    }

    void opening(IModalCallback event) {
        event.replyModal(Modal.create(OPENING, "開始残高")
                .addComponents(text("account", "口座名または科目ID", true, 80),
                        text("date", "基準日（例 2026-12-01）", true, 10),
                        text("amount", "開始残高（円・0円可）", true, 15))
                .build()).queue();
    }

    void button(ButtonInteractionEvent event, boolean permitted, boolean admin) {
        String id = event.getComponentId();
        if (!permitted) {
            event.reply("家計ぼっとの利用が許可されていません。").setEphemeral(true).queue();
            return;
        }
        if (id.equals(OPENING)) {
            if (admin) {
                opening(event);
            } else {
                event.reply("開始残高を設定できるのは管理者だけです。").setEphemeral(true).queue();
            }
            return;
        }
        if (id.startsWith(PERIOD)) {
            String[] selection = id.substring(PERIOD.length()).split(":", 2);
            ViewOptions options = periodView(selection, event.getUser().getId());
            if (options == null) {
                event.reply(EXPIRED).setEphemeral(true).queue();
                return;
            }
            if (selection[0].equals("custom")) {
                event.replyModal(Modal.create(id, "帳票の期間")
                        .addComponents(text("start", "開始日（例 12/1 または 2026-12-01）", true, 10),
                                text("end", "終了日（当日までなら空欄）", false, 10)).build())
                        .queue(ignored -> event.getMessage().editMessageComponents(List.of()).queue());
            } else {
                try {
                    Period period = Period.preset(selection[0], LocalDate.now(JST));
                    event.editMessage(LOADING_REPORT).setComponents(List.of())
                            .queue(hook -> Thread.startVirtualThread(() -> showView(hook, period, options)));
                } catch (IllegalArgumentException failure) {
                    event.reply(failure.getMessage()).setEphemeral(true).queue();
                }
            }
            return;
        }
        if (isCorrectionEdit(id)) {
            correctionButton(event, id, AccountPages.FIRST, permitted);
            return;
        }
        String[] parts = id.split(":", 5);
        Pending action = parts.length == 5 ? lookup(parts[4], event.getUser().getId()) : null;
        if (action == null || action.opening() != null && !admin) {
            event.reply(EXPIRED).setEphemeral(true).queue();
            return;
        }
        String token = parts[4];
        switch (parts[3]) {
            case "cancel", "save" -> {
                boolean cancel = "cancel".equals(parts[3]);
                boolean canSubmit = cancel ? action.target() != null && action.correction() == null
                        : action.correction() != null || action.opening() != null;
                if (canSubmit) {
                    event.deferEdit().queue(hook -> Thread.startVirtualThread(() -> commit(hook, token, action)));
                } else {
                    event.reply(EXPIRED).setEphemeral(true).queue();
                }
            }
            case "close" -> {
                pending.remove(token, action);
                event.editMessage("変更を確定しませんでした。").setComponents(List.of()).queue();
            }
            default -> event.reply(EXPIRED).setEphemeral(true).queue();
        }
    }

    void modal(ModalInteractionEvent event, boolean permitted, boolean admin) {
        String id = event.getModalId();
        if (!permitted || id.equals(OPENING) && !admin) {
            event.reply("この操作の利用が許可されていません。").setEphemeral(true).queue();
            return;
        }
        try {
            if (id.equals(PERIOD + "custom") || id.startsWith(PERIOD + "custom:")) {
                ViewOptions options = periodView(id.substring(PERIOD.length()).split(":", 2), event.getUser().getId());
                if (options == null) {
                    event.reply(EXPIRED).setEphemeral(true).queue();
                    return;
                }
                var period = Period.parse(value(event, "start"), value(event, "end"), LocalDate.now(JST));
                if (event.getMessage() != null) {
                    event.editMessage(LOADING_REPORT).setComponents(List.of())
                            .queue(hook -> Thread.startVirtualThread(() -> showView(hook, period, options)));
                } else {
                    event.deferReply().queue(hook -> Thread.startVirtualThread(() -> showView(hook, period, options)));
                }
            } else if (id.equals(OPENING)) {
                String account = value(event, "account");
                LocalDate date = Period.date(value(event, "date"), LocalDate.now(JST));
                long amount = amount(value(event, "amount"), true);
                String user = event.getUser().getId();
                event.deferReply(true).queue(hook -> Thread.startVirtualThread(
                        () -> prepareOpening(hook, user, account, date, amount)));
            } else if (isCorrectionEdit(id)) {
                Pending action = lookup(id.substring(CORRECTION_EDIT.length()), event.getUser().getId());
                if (action == null || action.target() == null || action.correction() != null) {
                    event.reply(EXPIRED).setEphemeral(true).queue();
                    return;
                }
                String rawAmount = value(event, "amount");
                String memo = value(event, "memo");
                var correction = new Correction(rawAmount.isEmpty() ? null : amount(rawAmount, false),
                        value(event, "category"), value(event, "from"), value(event, "to"),
                        memo.isEmpty() ? null : CLEAR_MEMO.equals(memo) ? "" : memo);
                event.deferReply(true).queue(hook -> Thread.startVirtualThread(() -> prepareCorrection(hook, action, correction)));
            } else {
                event.reply(EXPIRED).setEphemeral(true).queue();
            }
        } catch (IllegalArgumentException failure) {
            event.reply(failure.getMessage()).setEphemeral(true).queue();
        }
    }

    void correctionButton(ButtonInteractionEvent event, String id, AccountPages pages, boolean permitted) {
        if (!permitted) {
            event.reply("家計ぼっとの利用が許可されていません。").setEphemeral(true).queue();
            return;
        }
        Pending action = lookup(id.substring(CORRECTION_EDIT.length()), event.getUser().getId());
        if (action == null || action.target() == null || action.correction() != null) {
            event.reply(EXPIRED).setEphemeral(true).queue();
            return;
        }
        var fields = TransactionForm.accountChoices(action.target().type(), action.accounts());
        var prompt = KakeiInteractions.accountPrompt(id, fields, pages, visible -> correctionModal(id, visible));
        if (prompt.modal() != null) {
            event.replyModal(prompt.modal()).queue();
        } else {
            event.reply(prompt.text()).addComponents(ActionRow.of(prompt.buttons()))
                    .setAllowedMentions(List.of()).setEphemeral(true).queue();
        }
    }

    static Modal correctionModal(String id, List<AccountChoice> fields) {
        var modal = Modal.create(id, "取引の訂正");
        modal.addComponents(text("amount", "訂正後金額（変更する場合）", false, 15));
        fields.stream().filter(field -> !field.choices().isEmpty())
                .forEach(field -> modal.addComponents(field.label(false)));
        modal.addComponents(Label.of("訂正後メモ（消去する場合は「（削除）」）",
                TextInput.create("memo", TextInputStyle.PARAGRAPH).setRequired(false).setMaxLength(1000).build()));
        return modal.build();
    }

    private void prepareCorrection(InteractionHook hook, Pending pendingAction, Correction correction) {
        try {
            var accounts = sheets.readMaster(pendingAction.book());
            var target = pendingAction.target();
            JournalEntry after = correction.preview(target, accounts);
            String token = store(pendingAction.user(), pendingAction.book(), target, correction, null, null, List.of());
            confirm(hook, "訂正後 " + after.id() + "\n" + details(after, accounts), token);
        } catch (IOException | RuntimeException failure) {
            respond(hook, message(failure));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            respond(hook, UNAVAILABLE);
        }
    }

    private void prepareOpening(InteractionHook hook, String user, String name, LocalDate date, long amount) {
        try {
            String book = linked();
            List<MasterAccount> accounts = sheets.readMaster(book);
            var matches = accounts.stream().filter(account -> account.enabled() && account.kind().isAccount())
                    .filter(account -> name.equals(account.id()) || name.equals(account.name())).toList();
            if (matches.size() != 1) {
                throw new IllegalArgumentException("有効な口座名または科目IDを指定してください。同名の場合は科目IDを使ってください。");
            }
            MasterAccount account = matches.getFirst();
            JournalEntry before = journal.findOpening(book, account.id(), date).orElse(null);
            var submission = new JournalSubmission(UUID.randomUUID(), Type.OPENING, date, amount,
                    "", "", account.id(), "", "");
            String token = store(user, book, null, null, submission, before, List.of());
            String existing = before == null ? "未設定" : before.date() + " / " + yen(before.amount());
            confirm(hook, "開始残高 " + account.name() + "\n指定日の登録内容 " + existing
                    + "\n設定後 " + date + " / " + yen(amount), token);
        } catch (IOException | RuntimeException failure) {
            respond(hook, message(failure));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            respond(hook, UNAVAILABLE);
        }
    }

    private void commit(InteractionHook hook, String token, Pending action) {
        try {
            if (!action.book().equals(linked())) {
                throw new IllegalArgumentException("連携先が変わりました。操作を開き直してください。");
            }
            String result;
            if (action.opening() != null) {
                String id = journal.setOpening(action.book(), action.user(), action.opening(), action.before());
                result = "開始残高を設定しました " + id;
            } else {
                CorrectionTarget target = action.target();
                String id = journal.amend(action.book(), action.user(), UUID.fromString(token), target.entry().id(),
                        target.snapshot(), action.correction());
                result = (action.correction() == null ? "取り消しました " : "訂正しました ") + id;
            }
            pending.remove(token, action);
            respond(hook, result);
        } catch (IOException failure) {
            hook.editOriginal("変更結果を確認できませんでした。同じボタンで再試行してください。")
                    .setComponents(ActionRow.of(Button.primary(FIX + (action.target() != null && action.correction() == null
                            ? "cancel:" : "save:") + token, "同じ操作を再試行"))).queue();
        } catch (RuntimeException failure) {
            pending.remove(token, action);
            respond(hook, message(failure));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            respond(hook, "操作が中断されました。仕訳帳で結果を確認してください。");
        }
    }

    private String storePeriodView(String user, ViewOptions options) {
        Instant now = Instant.now();
        periodViews.values().removeIf(view -> !view.expires().isAfter(now));
        String token = UUID.randomUUID().toString();
        periodViews.put(token, new PeriodView(user, options, now.plusSeconds(900)));
        return ":" + token;
    }

    private ViewOptions periodView(String[] selection, String user) {
        if (selection.length == 1) {
            return new ViewOptions(false, "");
        }
        PeriodView view = periodViews.get(selection[1]);
        return view != null && view.user().equals(user) && view.expires().isAfter(Instant.now()) ? view.options() : null;
    }

    private void showView(InteractionHook hook, Period period, ViewOptions options) {
        boolean published = false;
        try {
            String book = linked();
            List<String> messages;
            List<List<ViewReportImages.Image>> images;
            if (options.listing()) {
                var listing = journal.listing(book, period.start(), period.end(), options.category());
                messages = List.of("仕訳帳（" + listing.lines().size() + "件）");
                images = List.of(ViewReportImages.journal(listing, period));
            } else {
                LocalDate today = LocalDate.now(JST);
                var scheduled = plans.linkedPlans();
                if (!book.equals(scheduled.spreadsheetId())) {
                    throw new IllegalArgumentException("連携先が変わりました。コマンドを実行し直してください。");
                }
                var report = journal.report(book, period.start(), period.end(), today);
                messages = ViewSchedule.messages(today, report.cashToday(), scheduled.plans().values());
                images = List.of(ViewReportImages.trend(report, period), ViewReportImages.balance(report, period));
            }
            hook.editOriginal(messages.getFirst()).setAllowedMentions(List.of())
                    .setFiles(images.stream().map(pages -> upload(pages.getFirst())).toList()).complete();
            published = true;
            for (String message : messages.subList(1, messages.size())) {
                hook.sendMessage(message).setAllowedMentions(List.of()).complete();
            }
            images.stream().flatMap(pages -> pages.stream().skip(1))
                    .forEachOrdered(image -> hook.sendFiles(upload(image)).complete());
        } catch (IOException | RuntimeException failure) {
            if (published) {
                hook.sendMessage("予定または帳票の続きの送信に失敗しました。").queue();
            } else {
                respond(hook, message(failure));
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            respond(hook, UNAVAILABLE);
        }
    }

    private static FileUpload upload(ViewReportImages.Image image) {
        return FileUpload.fromData(image.png(), image.filename());
    }

    private String linked() throws IOException {
        String id = spreadsheet.currentId();
        if (id.isEmpty()) {
            throw new IllegalArgumentException("先にスプレッドシートの連携先を設定してください。");
        }
        return id;
    }

    private static String details(JournalEntry entry, List<MasterAccount> accounts) {
        return entry.date() + " / " + yen(entry.amount())
                + "\n借方 " + name(accounts, entry.debit()) + " / 貸方 " + name(accounts, entry.credit())
                + (entry.memo().isEmpty() ? "" : "\nメモ " + entry.memo());
    }

    private static String name(List<MasterAccount> accounts, String id) {
        return accounts.stream().filter(account -> account.id().equals(id)).map(MasterAccount::name).findFirst().orElse(id);
    }

    static String yen(Number amount) {
        return NumberFormat.getIntegerInstance(Locale.JAPAN).format(amount) + " 円";
    }

    private static Label text(String id, String label, boolean required, int limit) {
        return Label.of(label, TextInput.create(id, TextInputStyle.SHORT).setRequired(required).setMaxLength(limit).build());
    }

    static String value(ModalInteractionEvent event, String field) {
        return TransactionForm.value(event, field);
    }

    static long amount(String value, boolean zeroOk) {
        if (!value.matches(zeroOk ? "0|[1-9][0-9]{0,14}" : "[1-9][0-9]{0,14}")) {
            throw new IllegalArgumentException((zeroOk ? "残高は0円以上" : "金額は1円以上") + "15桁以内の整数で指定してください。");
        }
        return Long.parseLong(value);
    }

    private static String message(Exception failure) {
        return switch (failure) {
            case JournalStore.TransactionMissing ignored -> "該当する取引IDがありません。";
            case JournalStore.TransactionChanged ignored -> "内容が変わりました。もう一度対象を表示してください。";
            case JournalStore.OperationConflict ignored -> "同じ操作IDが別の内容で使われています。";
            case IllegalArgumentException invalid -> invalid.getMessage();
            default -> UNAVAILABLE;
        };
    }

    private String store(String user, String book, CorrectionTarget target, Correction correction,
                         JournalSubmission opening, JournalEntry before, List<MasterAccount> accounts) {
        Instant now = Instant.now();
        pending.entrySet().removeIf(entry -> !entry.getValue().expires().isAfter(now));
        String token = UUID.randomUUID().toString();
        pending.put(token, new Pending(user, book, target, correction, opening, before, accounts, now.plusSeconds(900)));
        return token;
    }

    private Pending lookup(String token, String user) {
        Pending action = pending.get(token);
        return action != null && action.user().equals(user) && action.expires().isAfter(Instant.now()) ? action : null;
    }

    private static void confirm(InteractionHook hook, String body, String token) {
        hook.editOriginal(body).setAllowedMentions(List.of())
                .setComponents(ActionRow.of(Button.success(FIX + "save:" + token, "確定"),
                        Button.secondary(FIX + "close:" + token, "閉じる"))).queue();
    }

    private static void respond(InteractionHook hook, String body) {
        hook.editOriginal(body).setAllowedMentions(List.of()).setComponents(List.of()).queue();
    }

    private record Pending(String user, String book, CorrectionTarget target, Correction correction,
                           JournalSubmission opening, JournalEntry before, List<MasterAccount> accounts, Instant expires) {}

    private record ViewOptions(boolean listing, String category) {}

    private record PeriodView(String user, ViewOptions options, Instant expires) {}

    record Period(LocalDate start, LocalDate end) {
        Period {
            if (end.isBefore(start)) {
                throw new IllegalArgumentException("終了日は開始日以降を指定してください。");
            }
        }

        static Period preset(String name, LocalDate today) {
            LocalDate first = today.withDayOfMonth(1);
            return switch (name) {
                case "today" -> new Period(today, today);
                case "month" -> new Period(first, first.plusMonths(1).minusDays(1));
                case "last" -> new Period(first.minusMonths(1), first.minusDays(1));
                case "week" -> new Period(today.minusDays(6), today);
                default -> throw new IllegalArgumentException("期間を選び直してください。");
            };
        }

        static Period parse(String start, String end, LocalDate today) {
            return new Period(date(start, today), end.isBlank() ? today : date(end, today));
        }

        static LocalDate date(String input, LocalDate today) {
            String value = input.strip();
            try {
                if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                    return LocalDate.parse(value);
                }
                if (value.matches("(?:[0-9]{4}/)?[0-9]{1,2}/[0-9]{1,2}")) {
                    int[] parts = Arrays.stream(value.split("/")).mapToInt(Integer::parseInt).toArray();
                    int last = parts.length - 1;
                    return LocalDate.of(parts.length == 3 ? parts[0] : today.getYear(), parts[last - 1], parts[last]);
                }
            } catch (java.time.DateTimeException failure) {
                throw new IllegalArgumentException("存在する日付を指定してください。例 " + today, failure);
            }
            throw new IllegalArgumentException("日付は YYYY-MM-DD または M/D で指定してください。");
        }
    }
}
