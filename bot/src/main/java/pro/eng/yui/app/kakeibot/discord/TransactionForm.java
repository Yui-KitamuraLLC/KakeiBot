package pro.eng.yui.app.kakeibot.discord;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;

import net.dv8tion.jda.api.components.Component;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.selections.SelectMenu;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.modals.Modal;

import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Type;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Kind;

final class TransactionForm {
    private static final String PREFIX = "kakei:transaction:";

    private TransactionForm() {
    }

    static Type commandType(String command) {
        return switch (command == null ? "" : command) {
            case "in" -> Type.IN;
            case "out" -> Type.OUT;
            case "move" -> Type.MOVE;
            default -> null;
        };
    }

    static Type actionType(String id) {
        return id.startsWith(PREFIX) ? commandType(id.substring(PREFIX.length()).split(":", 2)[0]) : null;
    }

    private static String actionId(Type type) {
        return PREFIX + type.name().toLowerCase(Locale.ROOT);
    }

    static String openId(Type type, String receiptMessage) {
        return actionId(type) + receiptSuffix(receiptMessage);
    }

    static String modalId(Type type, String book, String receiptMessage) {
        return actionId(type) + ":" + UUID.nameUUIDFromBytes(book.getBytes(StandardCharsets.UTF_8))
                + receiptSuffix(receiptMessage);
    }

    private static String receiptSuffix(String receiptMessage) {
        return receiptMessage.isEmpty() ? "" : ":" + receiptMessage;
    }

    static String receiptMessage(String action) {
        String lastPart = action.substring(action.lastIndexOf(':') + 1);
        return lastPart.matches("[1-9][0-9]{0,19}") ? lastPart : "";
    }

    static Modal create(Type type, String book, String receiptMessage, List<MasterAccount> master) {
        if (master.isEmpty()) {
            throw new IllegalArgumentException("科目マスタを読み込めませんでした。連携先を確認してください。");
        }
        String title = switch (type) {
            case IN -> "収入を登録";
            case OUT -> receiptMessage.isEmpty() ? "支出を登録" : "レシート付き支出を登録";
            case MOVE -> "振替を登録";
            default -> throw new IllegalArgumentException("取引種別を確認してください。");
        };
        var form = Modal.create(modalId(type, book, receiptMessage), title)
                .addComponents(Label.of("金額（円）", text("amount", TextInputStyle.SHORT, true, 15)));
        switch (type) {
            case IN -> form.addComponents(
                    accountField(master, "category", "収入科目", kind -> kind == Kind.INCOME),
                    accountField(master, "to", "入金先", kind -> kind == Kind.CASH || kind == Kind.DEPOSIT));
            case OUT -> form.addComponents(
                    accountField(master, "category", "費目", kind -> kind == Kind.EXPENSE),
                    accountField(master, "from", "支払元",
                            kind -> kind == Kind.CASH || kind == Kind.DEPOSIT || kind == Kind.CARD));
            case MOVE -> form.addComponents(
                    accountField(master, "from", "振替元", Kind::isAccount),
                    accountField(master, "to", "振替先", Kind::isAccount));
            default -> throw new IllegalArgumentException("取引種別を確認してください。");
        }
        return form
                .addComponents(
                        Label.of("取引日", "YYYY-MM-DD（空欄は JST の当日）",
                                text("date", TextInputStyle.SHORT, false, 10)),
                        Label.of("メモ", text("memo", TextInputStyle.PARAGRAPH, false, 1000)))
                .build();
    }

    private static Label accountField(List<MasterAccount> master, String id, String label, Predicate<Kind> allowed) {
        var choices = master.stream().filter(account -> account.enabled() && allowed.test(account.kind())).toList();
        if (choices.isEmpty()) {
            throw new IllegalArgumentException("選択できる" + label + "がありません。科目マスタを確認してください。");
        }
        if (choices.size() > SelectMenu.OPTIONS_MAX_AMOUNT) {
            return Label.of(label, "科目マスタの科目IDを入力してください。", text(id, TextInputStyle.SHORT, true, 80));
        }
        var menu = StringSelectMenu.create(id).setRequired(true);
        for (MasterAccount account : choices) {
            menu.addOption(account.name(), account.id(), account.kind().label() + " / " + account.id());
        }
        return Label.of(label, menu.build());
    }

    static JournalSubmission submission(ModalInteractionEvent event, Type type, String receiptUrl) {
        String date = value(event, "date");
        String amount = value(event, "amount");
        if (!amount.matches("[0-9]{1,15}")) {
            throw new IllegalArgumentException("金額は1円以上15桁以内の整数で指定してください。");
        }
        return new JournalSubmission(KakeiInteractions.discordOperationId(event.getId()), type,
                date.isEmpty() ? null : KakeiInteractions.parseDate(date), Long.parseLong(amount),
                value(event, "category"), value(event, "from"), value(event, "to"), "", value(event, "memo"), receiptUrl);
    }

    private static TextInput text(String id, TextInputStyle style, boolean required, int limit) {
        return TextInput.create(id, style).setRequired(required).setMaxLength(limit).build();
    }

    private static String value(ModalInteractionEvent event, String id) {
        var value = event.getValue(id);
        if (value == null) {
            return "";
        }
        return value.getType() == Component.Type.STRING_SELECT
                ? value.getAsStringList().stream().findFirst().orElse("")
                : value.getAsString().strip();
    }
}
