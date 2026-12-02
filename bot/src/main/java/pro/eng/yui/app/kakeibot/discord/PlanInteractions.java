package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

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

final class PlanInteractions {
    static final String EDIT = "plan:edit:";
    static final String REMOVE = "plan:remove:";
    static final String CANCEL = "plan:cancel:";
    private static final String UNAVAILABLE = "予定を処理できませんでした。保存先とスプレッドシートの接続を確認してください。";
    private static final String NOT_FOUND = "指定された予定が見つかりません。種別と予定IDを確認してください。";

    private final PlanStore store;
    private final SpreadsheetConfig spreadsheet;
    private final GoogleSheets sheets;

    PlanInteractions(PlanStore store, SpreadsheetConfig spreadsheet, GoogleSheets sheets) {
        this.store = store;
        this.spreadsheet = spreadsheet;
        this.sheets = sheets;
    }

    void command(SlashCommandInteractionEvent event) {
        Type type = "in".equals(option(event, "type")) ? Type.IN : Type.OUT;
        String id = option(event, "id");
        switch (event.getSubcommandName()) {
            case "add" -> defer(event, () -> {
                Details details = details(type, option(event, "date"),
                        event.getOption("static", false, OptionMapping::getAsBoolean),
                        option(event, "title"), option(event, "category"),
                        Long.toString(event.getOption("amount", 0L, OptionMapping::getAsLong)), option(event, "memo"), null);
                Plan plan = store.add(new Plan("P-" + event.getId(), type, details));
                return "予定を登録しました。\n" + describe(plan);
            });
            case "list" -> event.deferReply(false).queue(hook -> Thread.startVirtualThread(() -> list(event, type, hook)));
            case "status" -> defer(event, () -> {
                boolean paid = event.getOption("paid", false, OptionMapping::getAsBoolean);
                Plan plan = store.update(id, type, null, current -> current.paid() == paid ? current : current.setPaid(paid));
                return "支払状態を保存しました。\n" + describe(plan);
            });
            case "edit", "remove" -> {
                try {
                    Plan plan = store.snapshot().plans().get(id);
                    if (plan == null || plan.type() != type) {
                        event.reply(NOT_FOUND).queue();
                    } else if ("edit".equals(event.getSubcommandName())) {
                        event.replyModal(editForm(plan)).queue();
                    } else {
                        String owner = event.getUser().getId();
                        event.reply("この予定を削除しますか？\n" + describe(plan)).setAllowedMentions(List.of())
                                .addComponents(ActionRow.of(Button.danger(REMOVE + owner + ":" + key(plan), "削除する"),
                                        Button.secondary(CANCEL + owner, "キャンセル"))).queue();
                    }
                } catch (IOException failure) {
                    event.reply(UNAVAILABLE).queue();
                }
            }
            default -> event.reply("予定の操作を指定してください。").queue();
        }
    }

    private void list(SlashCommandInteractionEvent event, Type type, InteractionHook hook) {
        String text = result(() -> {
            String period = option(event, "period");
            String[] dates = period.split("[〜～]", -1);
            LocalDate from = period.isEmpty() ? LocalDate.MIN : KakeiInteractions.parseDate(dates[0]);
            LocalDate through = period.isEmpty() ? LocalDate.MAX : KakeiInteractions.parseDate(dates[1]);
            String category = option(event, "category");
            String state = option(event, "state");
            String plans = store.snapshot().plans().values().stream()
                    .filter(plan -> plan.type() == type)
                    .filter(plan -> type == Type.IN
                            ? (category.isEmpty() || category.equals(plan.details().category())
                                    || category.equals(plan.details().categoryName()))
                                    && !plan.day().isBefore(from) && !plan.day().isAfter(through)
                            : "all".equals(state) || plan.paid() == "paid".equals(state))
                    .sorted(Comparator.comparing(Plan::day).thenComparing(Plan::id))
                    .map(PlanInteractions::describe).collect(Collectors.joining("\n\n"));
            return plans.isEmpty() ? "該当する予定はありません。" : plans;
        });
        if (text.length() <= 2000) {
            hook.editOriginal(text).setAllowedMentions(List.of()).setSuppressEmbeds(true).queue();
        } else {
            hook.editOriginal("予定一覧を添付しました。").setFiles(
                    FileUpload.fromData(text.getBytes(StandardCharsets.UTF_8), "plans.txt")).queue();
        }
    }

    private static Modal editForm(Plan plan) {
        Details details = plan.details();
        var modal = Modal.create(EDIT + key(plan), plan.type() == Type.IN ? "入金予定を編集" : "支払予定を編集")
                .addComponents(input("date", "入力日（YYYY-MM-DD）", details.date(), 10, true, TextInputStyle.SHORT),
                        Label.of("土日でも入力日を使う", Checkbox.of("static", details.fixedDate())));
        if (plan.type() == Type.OUT) {
            modal.addComponents(input("title", "支払内容", details.title(), 120, true, TextInputStyle.SHORT));
        } else {
            modal.addComponents(input("category", "収入科目の名前またはID", details.category(), 100, true, TextInputStyle.SHORT),
                    input("amount", "予定金額（円）", Long.toString(details.amount()), 15, true, TextInputStyle.SHORT),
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

    void edit(ModalInteractionEvent event) {
        String[] key = event.getModalId().substring(EDIT.length()).split(":", -1);
        Type type = Type.valueOf(key[0]);
        defer(event, () -> {
            Plan current = store.snapshot().plans().get(key[1]);
            if (current == null || current.type() != type) {
                return NOT_FOUND;
            }
            var fixed = event.getValue("static");
            Details details = details(type, field(event, "date"), fixed != null && fixed.getAsBoolean(),
                    field(event, "title"), field(event, "category"), field(event, "amount"), field(event, "memo"),
                    current.details());
            Plan plan = store.update(key[1], type, key[2], old -> old.edit(details));
            return "予定を更新しました。\n" + describe(plan);
        });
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

    private Details details(Type type, String date, boolean fixedDate, String title, String category, String amount,
                            String memo, Details previous) throws IOException, InterruptedException {
        String day = KakeiInteractions.parseDate(date).toString();
        if (type == Type.OUT) {
            if (title.isEmpty() || title.length() > 120 || title.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("支払内容を120文字以内で入力してください。");
            }
            return new Details(day, fixedDate, title, "", "", 0, "");
        }
        long yen = amount.matches("[0-9]{1,15}") ? Long.parseLong(amount) : 0;
        if (yen < 1 || yen > JournalSubmission.MAX_AMOUNT) {
            throw new IllegalArgumentException("予定金額は1円以上の整数を入力してください。");
        }
        if (memo.length() > 500) {
            throw new IllegalArgumentException("メモを500文字以内で入力してください。");
        }
        if (previous != null && previous.category().equals(category)) {
            return new Details(day, fixedDate, "", category, previous.categoryName(), yen, memo);
        }
        String spreadsheetId = spreadsheet.currentId();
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
        return new Details(day, fixedDate, "", selected.id(), selected.name(), yen, memo);
    }

    static String describe(Plan plan) {
        Details details = plan.details();
        String effectiveDate = plan.day().toString();
        String summary = plan.id() + " ｜ " + effectiveDate
                + (effectiveDate.equals(details.date()) ? "" : "（入力日 " + details.date() + "）") + " ｜ ";
        if (plan.type() == Type.OUT) {
            return summary + (plan.paid() ? "支払済み" : "未払い") + " ｜ " + MarkdownSanitizer.escape(details.title());
        }
        return summary + MarkdownSanitizer.escape(details.categoryName()) + " ｜ "
                + NumberFormat.getIntegerInstance(Locale.JAPAN).format(details.amount()) + " 円"
                + (details.memo().isEmpty() ? "" : "\nメモ " + MarkdownSanitizer.escape(details.memo()));
    }

    private static String key(Plan plan) {
        return plan.type() + ":" + plan.id() + ":" + plan.revision();
    }

    private static String option(SlashCommandInteractionEvent event, String name) {
        return event.getOption(name, "", value -> value.getAsString().strip());
    }

    private static String field(ModalInteractionEvent event, String name) {
        var value = event.getValue(name);
        return value == null ? "" : value.getAsString().strip();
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
