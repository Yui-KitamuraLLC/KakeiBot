package pro.eng.yui.app.kakeibot.data.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.junit.jupiter.api.Test;

import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;

final class SpreadsheetLayoutTest {
    private static final String MASTER = """
            {"values":[["科目ID","科目名","分類","区分","有効"],
                       ["CASH","現金","資産","現金",true],
                       ["FOOD","食費","費用","費目",true],
                       ["SALARY","給料","収益","収入科目",true]]}
            """;

    @Test
    void acceptsRequiredSheetsWithExactEditableCells() {
        assertNull(inspect(sheets(sheet("科目マスタ", 5)), expectedValues()));
    }

    @Test
    void reportsMissingTabAndColumnsInTheWrongOrder() {
        Map<String, List<String>> wrongValues = expectedValues();
        wrongValues.put("'仕訳帳'!3:3", List.of("取引日", "取引ID", "借方科目", "貸方科目", "金額", "メモ", "入力元"));
        String findings = inspect(sheets(sheet("見本", 5)), wrongValues);
        assertTrue(findings.contains("「科目マスタ」がありません。"));
        assertTrue(findings.contains("「仕訳帳」の 3:3"));
    }

    @Test
    void rejectsWarningOnlyProtectionAndMissingCategoryFilterException() {
        DataArray sheets = sheets(sheet("科目マスタ", 5));
        sheets.getObject(1).getArray("protectedRanges").getObject(0).put("warningOnly", true);
        sheets.getObject(3).getArray("protectedRanges").getObject(0)
                .put("unprotectedRanges", DataArray.empty().add(range(0, 1, 1, 2)).add(range(0, 1, 3, 4)));
        String findings = inspect(sheets, expectedValues());
        assertTrue(findings.contains("「仕訳帳」をシート全体で保護"));
        assertTrue(findings.contains("「支出推移表」をシート全体で保護"));
    }

    @Test
    void rejectsAnotherRuleThatBlocksAnEditableCell() {
        DataArray sheets = sheets(sheet("科目マスタ", 5));
        sheets.getObject(3).getArray("protectedRanges")
                .add(DataObject.empty().put("range", range(0, 1, 5, 6)));
        assertTrue(inspect(sheets, expectedValues()).contains("「支出推移表」をシート全体で保護"));
    }

    @Test
    void reportsUndersizedInputGridBeforeRequestingLabels() {
        DataArray sheets = sheets(sheet("科目マスタ", 5));
        sheets.getObject(0).getObject("properties").getObject("gridProperties").put("columnCount", 4);
        String findings = inspect(sheets, expectedValues());
        assertTrue(findings.contains("「入力画面」には 28 行・5 列以上"));
    }

    @Test
    void validatesMasterSeedAndKindOfFixedCode() throws IOException {
        List<MasterAccount> master = GoogleSheets.parseMaster(MASTER);
        assertEquals(List.of("CASH", "FOOD", "SALARY"), master.stream().map(MasterAccount::id).toList());
        assertThrows(IOException.class, () -> GoogleSheets.parseMaster(MASTER.replace("CASH", "UNKNOWN")));
        assertThrows(IOException.class, () -> GoogleSheets.parseMaster(MASTER.replace("FOOD", "PENSION")));
        assertThrows(IOException.class, () -> GoogleSheets.parseMaster(MASTER.replace("現金\",\"資産", "現金\",\"負債")));
    }

    private static DataArray sheets(DataObject lastSheet) {
        return DataArray.empty()
                .add(sheet("入力画面", 5, range(1, 7, 3, 4), range(8, 14, 3, 4),
                        range(15, 20, 3, 4), range(21, 28, 3, 4)))
                .add(sheet("仕訳帳", 7, range(0, 1, 1, 2), range(0, 1, 3, 4)))
                .add(sheet("貸借対照表", 8, range(0, 1, 1, 2), range(0, 1, 3, 4)))
                .add(sheet("支出推移表", 6, range(0, 1, 1, 2), range(0, 1, 3, 4), range(0, 1, 5, 6)))
                .add(lastSheet);
    }

    private static DataObject sheet(String title, int columns, DataObject... exceptions) {
        return DataObject.empty()
                .put("properties", DataObject.empty().put("title", title).put("sheetType", "GRID")
                        .put("gridProperties", DataObject.empty().put("rowCount", 100).put("columnCount", columns)))
                .put("protectedRanges", DataArray.empty().add(DataObject.empty()
                        .put("range", DataObject.empty().put("sheetId", 0))
                        .put("unprotectedRanges", DataArray.fromCollection(List.of(exceptions)))));
    }

    private static DataObject range(int firstRow, int lastRow, int firstColumn, int lastColumn) {
        return DataObject.empty().put("startRowIndex", firstRow).put("endRowIndex", lastRow)
                .put("startColumnIndex", firstColumn).put("endColumnIndex", lastColumn);
    }

    private static String inspect(DataArray sheets, Map<String, List<String>> values) {
        SpreadsheetLayout layout = new SpreadsheetLayout(DataObject.empty().put("sheets", sheets));
        DataArray response = DataArray.empty();
        for (String range : layout.ranges()) {
            response.add(DataObject.empty().put("values", DataArray.empty().add(DataArray.fromCollection(values.get(range)))));
        }
        return layout.result(response);
    }

    private static Map<String, List<String>> expectedValues() {
        Map<String, List<String>> values = new HashMap<>();
        input(values, 2, "支出", "日付", "金額", "費目", "支払元", "支払先（任意）", "メモ");
        input(values, 9, "収入", "日付", "金額", "収入科目", "入金先", "入金元（任意）", "メモ");
        input(values, 16, "振替", "日付", "金額", "引出し元", "払込み先", "メモ");
        input(values, 22, "修正", "取引ID", "操作", "訂正後金額", "訂正後科目",
                "訂正後支払元・引出し元", "訂正後入金先・払込み先", "訂正後メモ");
        for (String sheet : List.of("仕訳帳", "貸借対照表", "支出推移表")) {
            values.put("'" + sheet + "'!A1", List.of("From"));
            values.put("'" + sheet + "'!C1", List.of("To"));
        }
        values.put("'仕訳帳'!3:3", List.of("取引ID", "取引日", "借方科目", "貸方科目", "金額", "メモ", "入力元"));
        values.put("'貸借対照表'!3:3", List.of("区分", "科目", "残高", "期間増減", "", "区分", "科目", "残高"));
        values.put("'貸借対照表'!A2", List.of("借方（資産）"));
        values.put("'貸借対照表'!F2", List.of("貸方（負債・純資産）"));
        values.put("'支出推移表'!3:3", List.of("月", "集計区分", "科目", "収入", "支出", "差引"));
        values.put("'支出推移表'!E1", List.of("科目"));
        values.put("'科目マスタ'!1:1", List.of("科目ID", "科目名", "分類", "区分", "有効"));
        return values;
    }

    private static void input(Map<String, List<String>> values, int row, String title, String... fields) {
        values.put("'入力画面'!B" + row, List.of(title));
        for (int index = 0; index < fields.length; index++) {
            values.put("'入力画面'!C" + (row + index), List.of(fields[index]));
        }
        values.put("'入力画面'!E" + (row + fields.length - 1), List.of("登録"));
    }
}
