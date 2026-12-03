package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.checkbox.Checkbox;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import pro.eng.yui.app.kakeibot.data.local.PlanStore;
import pro.eng.yui.app.kakeibot.data.local.SpreadsheetConfig;
import pro.eng.yui.app.kakeibot.data.remote.GoogleSheets;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;
import pro.eng.yui.app.kakeibot.domain.model.Plan;
import pro.eng.yui.app.kakeibot.domain.model.Plan.Details;
import pro.eng.yui.app.kakeibot.domain.model.Plan.Type;
import pro.eng.yui.app.kakeibot.domain.model.PlanDate;

final class PlanInteractions {
    static final String ADD = "plan:add:";
    static final String OPEN_ADD_IN = "plan:open-add:in";
    static final String EDIT = "plan:edit:";
    static final String OPEN_EDIT = "plan:open-edit:";
    static final String REMOVE = "plan:remove:";
    static final String CANCEL = "plan:cancel:";
    private static final String UNAVAILABLE = "予定を処理できませんでした。保存先とスプレッドシートの接続を確認してください。";
    private static final String NOT_FOUND = "指定された予定が見つかりません。種別と予定IDを確認してください。";

    private final PlanStore store;
    private final SpreadsheetConfig spreadsheet;
    private final GoogleSheets sheets;
    private final Map<String, PendingEdit> pendingEdits = new ConcurrentHashMap<>();

    PlanInteractions(PlanStore store, SpreadsheetConfig spreadsheet, GoogleSheets sheets) {
        this.store = store;
        this.spreadsheet = spreadsheet;
        this.sheets = sheets;
    }

    void command(SlashCommandInteractionEvent event) {
        Type type = "in".equals(option(event, "type")) ? Type.IN : Type.OUT;
        String id = option(event, "id");
        switch (event.getSubcommandName()) {
            case "list" -> event.deferReply(false).queue(hook -> Thread.startVirtualThread(() -> list(event, type, hook)));
            case "status" -> defer(event, () -> {
                boolean paid = event.getOption("paid", false, OptionMapping::getAsBoolean);
                String date = option(event, "date");
                LocalDate requested = date.isEmpty() ? null : KakeiInteractions.parseDate(date);
                LocalDate today = today();
                Plan plan = store.update(id, type, null, current ->
                        current.setPaid(requested == null ? current.nextDay(today) : requested, paid));
                return "支払状態を保存しました。\n" + describe(plan, requested == null ? plan.nextDay(today) : requested);
            });
            case "edit", "remove" -> event.deferReply(false).queue(hook ->
                    Thread.startVirtualThread(() -> prepareChange(event, type, id, hook)));
            default -> event.reply("予定の操作を指定してください。").queue();
        }
    }

    private void prepareChange(SlashCommandInteractionEvent event, Type type, String id, InteractionHook hook) {
        String owner = event.getUser().getId();
        var action = hook.editOriginal(NOT_FOUND).setAllowedMentions(List.of());
        String message = result(() -> {
            Plan plan = store.linkedPlans().plans().get(id);
            if (plan == null || plan.type() != type) {
                return NOT_FOUND;
            }
            if ("edit".equals(event.getSubcommandName())) {
                Instant now = Instant.now();
                pendingEdits.entrySet().removeIf(entry -> !now.isBefore(entry.getValue().expiresAt()));
                String token = event.getId();
                pendingEdits.put(owner, new PendingEdit(token, plan, now.plusSeconds(600)));
                action.setComponents(ActionRow.of(Button.primary(OPEN_EDIT + token, "編集画面を開く")));
                return "編集する予定\n" + describe(plan, plan.nextDay(today()));
            }
            action.setComponents(ActionRow.of(Button.danger(REMOVE + owner + ":" + key(plan), "削除する"),
                    Button.secondary(CANCEL + owner, "キャンセル")));
            return (plan.recurring() ? "この繰り返し予定をすべて削除しますか？\n" : "この予定を削除しますか？\n")
                    + describe(plan, plan.nextDay(today()));
        });
        action.setContent(message).queue();
    }

    void openEdit(ButtonInteractionEvent event) {
        String owner = event.getUser().getId();
        String token = event.getComponentId().substring(OPEN_EDIT.length());
        PendingEdit pending = pendingEdits.get(owner);
        if (pending == null || !pending.token().equals(token) || !Instant.now().isBefore(pending.expiresAt())
                || !pendingEdits.remove(owner, pending)) {
            event.reply("編集画面を開けませんでした。編集コマンドを実行し直してください。").setEphemeral(true).queue();
            return;
        }
        event.replyModal(editForm(pending.plan()))
                .queue(ignored -> event.getMessage().editMessageComponents(List.of()).queue());
    }

    private void list(SlashCommandInteractionEvent event, Type type, InteractionHook hook) {
        String text = result(() -> {
            String period = option(event, "period");
            String[] dates = period.split("[〜～]", -1);
            LocalDate from = period.isEmpty() ? today() : KakeiInteractions.parseDate(dates[0]);
            LocalDate through = period.isEmpty() ? null : KakeiInteractions.parseDate(dates[1]);
            String category = option(event, "category");
            String state = option(event, "state");
            String plans = store.linkedPlans().plans().values().stream()
                    .filter(plan -> plan.type() == type)
                    .filter(plan -> category.isEmpty() || category.equals(plan.details().category())
                            || category.equals(plan.details().categoryName()))
                    .flatMap(plan -> occurrences(plan, from, through))
                    .filter(occurrence -> type == Type.IN || "all".equals(state)
                            || occurrence.plan().paidOn(occurrence.date()) == "paid".equals(state))
                    .sorted(Comparator.comparing(Occurrence::date).thenComparing(occurrence -> occurrence.plan().id()))
                    .map(occurrence -> describe(occurrence.plan(), occurrence.date())).collect(Collectors.joining("\n\n"));
            return plans.isEmpty() ? "該当する予定はありません。" : plans;
        });
        if (text.length() <= 2000) {
            hook.editOriginal(text).setAllowedMentions(List.of()).setSuppressEmbeds(true).queue();
        } else {
            hook.editOriginal("予定一覧を添付しました。").setFiles(
                    FileUpload.fromData(text.getBytes(StandardCharsets.UTF_8), "plans.txt")).queue();
        }
    }

    static Stream<Occurrence> occurrences(Plan plan, LocalDate from, LocalDate through) {
        LocalDate date = plan.nextDay(from);
        if (through == null) {
            return Stream.of(new Occurrence(plan, date));
        }
        if (!plan.recurring()) {
            return date.isBefore(from) || date.isAfter(through) ? Stream.empty() : Stream.of(new Occurrence(plan, date));
        }
        return Stream.iterate(date, day -> !day.isAfter(through), day -> plan.nextDay(day.plusDays(1)))
                .map(day -> new Occurrence(plan, day));
    }

    static Modal addForm(Type type, String spreadsheetId, List<MasterAccount> accounts) {
        Label category = null;
        if (type == Type.IN) {
            if (accounts.isEmpty()) {
                throw new IllegalArgumentException("科目マスタを読み込めませんでした。連携先を確認してください。");
            }
            category = TransactionForm.accountField(accounts, "category", "収入科目",
                    kind -> kind == MasterAccount.Kind.INCOME);
        }
        var defaults = new Details("", false, "", "", "", 0, "");
        return form(addId(type, spreadsheetId), type == Type.IN ? "入金予定を登録" : "支払予定を登録",
                type, defaults, category);
    }

    private static String addId(Type type, String spreadsheetId) {
        return ADD + type + ":" + UUID.nameUUIDFromBytes(spreadsheetId.getBytes(StandardCharsets.UTF_8));
    }

    private static Modal editForm(Plan plan) {
        Details details = plan.details();
        Label category = plan.type() == Type.IN
                ? input("category", "収入科目の名前またはID", details.category(), 100, true, TextInputStyle.SHORT) : null;
        return form(EDIT + key(plan), plan.type() == Type.IN ? "入金予定を編集" : "支払予定を編集",
                plan.type(), details, category);
    }

    private static Modal form(String id, String title, Type type, Details details, Label category) {
        var modal = Modal.create(id, title)
                .addComponents(input("date", "予定日", details.date(), 12, true, TextInputStyle.SHORT)
                                .withDescription("例 YYYY-MM-DD、毎月25日、月末、偶数月15日、毎年4月15日、毎年2月末"),
                        Label.of("土日でも入力日を使う", Checkbox.of("static", details.fixedDate())));
        Label amount = input("amount", "予定金額（円）", details.amount() == 0 ? "" : Long.toString(details.amount()),
                15, type == Type.IN, TextInputStyle.SHORT);
        if (type == Type.OUT) {
            modal.addComponents(input("title", "支払内容", details.title(), 120, true, TextInputStyle.SHORT), amount);
        } else {
            modal.addComponents(category, amount,
                    input("memo", "メモ", details.memo(), 500, false, TextInputStyle.PARAGRAPH));
        }
        return modal.build();
    }

    private static Label input(String id, String label, String current, int limit, boolean required, TextInputStyle style) {
        TextInput.Builder field = TextInput.create(id, style).setMaxLength(limit).setRequired(required);
        if (!current.isEmpty()) {
            field.setValue(current);
        }
        return Label.of(label, field.build());
    }

    void add(ModalInteractionEvent event) {
        String modalId = event.getModalId();
        Type type = modalId.startsWith(ADD + Type.IN + ":") ? Type.IN : Type.OUT;
        defer(event, () -> {
            String spreadsheetId = spreadsheet.currentId();
            if (!modalId.equals(addId(type, spreadsheetId))) {
                return "連携先が変わりました。登録フォームを開き直してください。";
            }
            Details details = submittedDetails(event, spreadsheetId, type, null);
            LocalDate today = today();
            String startsOn = PlanDate.parse(details.date()).once() == null ? today.toString() : "";
            Plan plan = store.add(spreadsheetId, new Plan("P-" + event.getId(), type, details, startsOn));
            return "予定を登録しました。\n" + describe(plan, plan.nextDay(today));
        });
    }

    void edit(ModalInteractionEvent event) {
        String[] key = event.getModalId().substring(EDIT.length()).split(":", -1);
        Type type = Type.valueOf(key[0]);
        defer(event, () -> {
            var snapshot = store.linkedPlans();
            Plan current = snapshot.plans().get(key[1]);
            if (current == null || current.type() != type) {
                return NOT_FOUND;
            }
            Details details = submittedDetails(event, snapshot.spreadsheetId(), type, current.details());
            LocalDate today = today();
            Plan plan = store.update(snapshot.spreadsheetId(), key[1], type, key[2], old -> old.edit(details, today));
            return "予定を更新しました。\n" + describe(plan, plan.nextDay(today));
        });
    }

    private Details submittedDetails(ModalInteractionEvent event, String spreadsheetId, Type type, Details previous)
            throws IOException, InterruptedException {
        var fixed = event.getValue("static");
        return details(spreadsheetId, type, TransactionForm.value(event, "date"), fixed != null && fixed.getAsBoolean(),
                TransactionForm.value(event, "title"), TransactionForm.value(event, "category"),
                TransactionForm.value(event, "amount"), TransactionForm.value(event, "memo"), previous);
    }

    void remove(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        boolean cancel = id.startsWith(CANCEL);
        String[] key = id.substring((cancel ? CANCEL : REMOVE).length()).split(":", -1);
        if (!event.getUser().getId().equals(key[0])) {
            event.reply("この操作を確認できるのは削除コマンドを実行した利用者です。").setEphemeral(true).queue();
            return;
        }
        event.deferEdit().queue(hook -> Thread.startVirtualThread(() -> {
            String response = cancel ? "予定の削除をキャンセルしました。" : result(() -> {
                store.update(key[2], Type.valueOf(key[1]), key[3], previous -> null);
                return "予定を削除しました。 " + key[2];
            });
            hook.editOriginal(response).setComponents(List.of()).queue();
        }));
    }

    private Details details(String spreadsheetId, Type type, String date, boolean fixedDate, String title, String category, String amount,
                            String memo, Details previous) throws IOException, InterruptedException {
        PlanDate.parse(date);
        long yen = 0;
        if (type == Type.IN || !amount.isEmpty()) {
            yen = amount.matches("[0-9]{1,15}") ? Long.parseLong(amount) : 0;
            if (yen < 1 || yen > JournalSubmission.MAX_AMOUNT) {
                throw new IllegalArgumentException("予定金額は1円以上の整数を入力してください。");
            }
        }
        if (type == Type.OUT) {
            if (title.isEmpty() || title.length() > 120 || title.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("支払内容を120文字以内で入力してください。");
            }
            return new Details(date, fixedDate, title, "", "", yen, "");
        }
        if (memo.length() > 500) {
            throw new IllegalArgumentException("メモを500文字以内で入力してください。");
        }
        if (previous != null && previous.category().equals(category)) {
            return new Details(date, fixedDate, "", category, previous.categoryName(), yen, memo);
        }
        if (spreadsheetId.isEmpty()) {
            throw new IllegalArgumentException("先にスプレッドシートの連携先を設定してください。");
        }
        List<MasterAccount> accounts = sheets.readMaster(spreadsheetId).stream()
                .filter(account -> account.kind() == MasterAccount.Kind.INCOME && account.enabled()).toList();
        MasterAccount selected = accounts.stream().filter(account -> account.id().equals(category)).findFirst().orElse(null);
        if (selected == null) {
            List<MasterAccount> names = accounts.stream().filter(account -> account.name().equals(category)).toList();
            if (names.size() != 1) {
                throw new IllegalArgumentException("科目マスタから有効な収入科目を指定してください。");
            }
            selected = names.getFirst();
        }
        return new Details(date, fixedDate, "", selected.id(), selected.name(), yen, memo);
    }

    static String describe(Plan plan, LocalDate date) {
        Details details = plan.details();
        String effectiveDate = date.toString();
        String summary = plan.id() + " ｜ " + effectiveDate
                + (plan.recurring() ? "（" + details.date() + "）"
                        : effectiveDate.equals(details.date()) ? "" : "（入力日 " + details.date() + "）") + " ｜ ";
        String amount = " ｜ " + NumberFormat.getIntegerInstance(Locale.JAPAN).format(details.amount()) + " 円";
        if (plan.type() == Type.OUT) {
            return summary + (plan.paidOn(date) ? "支払済み" : "未払い") + " ｜ " + MarkdownSanitizer.escape(details.title())
                    + (details.amount() == 0 ? "" : amount);
        }
        return summary + MarkdownSanitizer.escape(details.categoryName()) + amount
                + (details.memo().isEmpty() ? "" : "\nメモ " + MarkdownSanitizer.escape(details.memo()));
    }

    private static LocalDate today() {
        return LocalDate.now(PlanAlerts.JST);
    }

    private record PendingEdit(String token, Plan plan, Instant expiresAt) {}

    record Occurrence(Plan plan, LocalDate date) {}

    private static String key(Plan plan) {
        return plan.type() + ":" + plan.id() + ":" + plan.revision();
    }

    private static String option(SlashCommandInteractionEvent event, String name) {
        return event.getOption(name, "", value -> value.getAsString().strip());
    }

    private static void defer(IReplyCallback event, Operation action) {
        event.deferReply(false).queue(hook -> Thread.startVirtualThread(() -> hook.editOriginal(result(action))
                .setAllowedMentions(List.of()).setSuppressEmbeds(true).queue()));
    }

    private static String result(Operation action) {
        try {
            return action.run();
        } catch (DateTimeParseException failure) {
            return "日付は YYYY-MM-DD 形式で指定してください。";
        } catch (IllegalArgumentException failure) {
            return failure.getMessage();
        } catch (IOException failure) {
            return UNAVAILABLE;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return "予定の処理が中断されました。";
        }
    }

    @FunctionalInterface
    private interface Operation {
        String run() throws IOException, InterruptedException;
    }
}
