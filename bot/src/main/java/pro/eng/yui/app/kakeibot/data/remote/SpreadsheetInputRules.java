package pro.eng.yui.app.kakeibot.data.remote;

import java.util.Arrays;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Kind;

final class SpreadsheetInputRules {
    static final String TITLE = "入力候補";
    static final String MARKER = "kakeibot-input-rules-v1";
    private static final int INPUT_COLUMN = 3;

    private SpreadsheetInputRules() {}

    static DataArray requests(int inputId, int choicesId, int masterRows, String editor) {
        DataArray requests = DataArray.empty();
        Choices[] lists = Choices.values();
        Object[] formulas = Arrays.stream(lists).map(Choices::formula).toArray();
        SpreadsheetInitializer.addHiddenTab(requests, choicesId, TITLE, Math.max(1000, masterRows), lists.length,
                new Object[][] {{MARKER}, formulas}, editor);

        for (int row : new int[] {2, 9, 16}) {
            rule(requests, inputId, row, "DATE_BETWEEN", true, false,
                    "2000年から2099年までの日付を入力してください。", "=DATE(2000,1,1)", "=DATE(2099,12,31)");
        }
        for (int row : new int[] {3, 10, 17, 24}) {
            String cell = "D" + row;
            String amount = "=IFERROR(OR(ISBLANK(%1$s),AND(ISNUMBER(%1$s),%1$s=INT(%1$s),%1$s>=1,%1$s<=%2$d)),FALSE)"
                    .formatted(cell, JournalSubmission.MAX_AMOUNT);
            rule(requests, inputId, row, "CUSTOM_FORMULA", true, false, "1円以上15桁以内の整数を入力してください。", amount);
        }
        dropdown(requests, inputId, Choices.EXPENSE, 4);
        dropdown(requests, inputId, Choices.PAYMENT, 5);
        dropdown(requests, inputId, Choices.INCOME, 11);
        dropdown(requests, inputId, Choices.RECEIPT, 12);
        dropdown(requests, inputId, Choices.ACCOUNT, 18, 19, 26, 27);
        dropdown(requests, inputId, Choices.CATEGORY, 25);
        rule(requests, inputId, 23, "ONE_OF_LIST", true, true, "操作を選択してください。", "訂正", "取消");
        return requests;
    }

    private static void dropdown(DataArray requests, int sheetId, Choices choices, int... rows) {
        for (int row : rows) {
            // The sheet-entry script also accepts manually entered account IDs.
            rule(requests, sheetId, row, "ONE_OF_RANGE", false, true,
                    "科目マスタの有効な科目を選択するか、科目IDを入力してください。", choices.range());
        }
    }

    static String paymentFormula() {
        return Choices.PAYMENT.formula().value();
    }

    static DataArray updatePaymentChoices(int sheetId) {
        int column = Choices.PAYMENT.ordinal();
        DataObject cell = DataObject.empty().put("userEnteredValue",
                DataObject.empty().put("formulaValue", paymentFormula()));
        return DataArray.empty().add(DataObject.empty().put("repeatCell", DataObject.empty()
                .put("range", SpreadsheetReports.grid(sheetId, 1, 2, column, column + 1))
                .put("cell", cell).put("fields", "userEnteredValue")));
    }

    private static void rule(DataArray requests, int sheetId, int row, String type, boolean strict, boolean dropdown,
                             String message, String... values) {
        DataArray conditionValues = DataArray.empty();
        for (String value : values) {
            conditionValues.add(DataObject.empty().put("userEnteredValue", value));
        }
        DataObject condition = DataObject.empty().put("type", type).put("values", conditionValues);
        DataObject validation = DataObject.empty().put("condition", condition).put("strict", strict)
                .put("showCustomUi", dropdown).put("inputMessage", message);
        DataObject range = SpreadsheetReports.grid(sheetId, row - 1, row, INPUT_COLUMN, INPUT_COLUMN + 1);
        requests.add(DataObject.empty().put("setDataValidation", DataObject.empty()
                .put("range", range).put("rule", validation)));
    }

    private enum Choices {
        EXPENSE(Kind.EXPENSE), PAYMENT(Kind::isAccount),
        INCOME(Kind.INCOME), RECEIPT(Kind.CASH, Kind.DEPOSIT),
        ACCOUNT(Kind::isAccount), CATEGORY(Kind.EXPENSE, Kind.INCOME);

        private final String kinds;

        Choices(Kind... kinds) {
            this.kinds = Arrays.stream(kinds).map(Kind::label).collect(Collectors.joining("|"));
        }

        Choices(Predicate<Kind> allowed) {
            this(Arrays.stream(Kind.values()).filter(allowed).toArray(Kind[]::new));
        }

        String range() {
            char column = (char) ('A' + ordinal());
            return "='%s'!$%c$2:$%c".formatted(TITLE, column, column);
        }

        SpreadsheetInitializer.Formula formula() {
            String master = "'" + SpreadsheetLayout.MASTER_NAME + "'!";
            return new SpreadsheetInitializer.Formula(("=IFNA(SORT(UNIQUE(FILTER(%1$sB2:B,%1$sA2:A<>\"\","
                    + "%1$sE2:E=TRUE,ARRAYFORMULA(REGEXMATCH(%1$sD2:D,\"^(%2$s)$\"))))),\"\")").formatted(master, kinds));
        }
    }
}
