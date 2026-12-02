package pro.eng.yui.app.kakeibot.data.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.junit.jupiter.api.Test;

final class SpreadsheetInitializerTest {
    @Test
    void buildsOneAdditiveBatchWithProtectedTabsAndPresetMaster() {
        DataArray batch = SpreadsheetInitializer.requests(new SpreadsheetLayout(DataObject.fromJson("""
                {"sheets":[{"properties":{"sheetId":1,"title":"シート1"}}]}
                """)), "bot@example.invalid");
        Set<Integer> ids = new HashSet<>();
        Map<Integer, String> titles = new HashMap<>();
        Map<String, DataArray> rows = new HashMap<>();
        Map<String, DataArray> editable = new HashMap<>();
        for (int i = 0; i < batch.length(); i++) {
            if (batch.getObject(i).optObject("addSheet").isEmpty()) {
                continue;
            }
            DataObject properties = batch.getObject(i).getObject("addSheet").getObject("properties");
            int id = properties.getInt("sheetId");
            assertTrue(id != 1 && ids.add(id));
            String title = properties.getString("title");
            titles.put(id, title);
            DataObject update = batch.getObject(i + 1).getObject("updateCells");
            assertEquals(id, update.getObject("start").getInt("sheetId"));
            rows.put(title, update.getArray("rows"));
            DataObject protection = batch.getObject(i + 2).getObject("addProtectedRange")
                    .getObject("protectedRange");
            assertEquals(id, protection.getObject("range").getInt("sheetId"));
            assertEquals(1, protection.getObject("range").toMap().size());
            assertEquals("bot@example.invalid", protection.getObject("editors").getArray("users").getString(0));
            editable.put(title, protection.getArray("unprotectedRanges"));
        }
        assertEquals(Set.of("入力画面", "仕訳帳", "貸借対照表", "支出推移表", "科目マスタ"), rows.keySet());
        assertEquals("費目", value(rows.get("入力画面"), 4, 3).getString("stringValue"));
        assertEquals("登録", value(rows.get("入力画面"), 28, 5).getString("stringValue"));
        assertEquals("科目", value(rows.get("支出推移表"), 1, 5).getString("stringValue"));
        assertEquals(3, editable.get("支出推移表").length());
        assertEquals(0, editable.get("科目マスタ").length());
        DataArray master = rows.get("科目マスタ");
        assertEquals(21, master.length());
        assertEquals("CASH", value(master, 2, 1).getString("stringValue"));
        assertTrue(value(master, 2, 5).getBoolean("boolValue"));
        assertEquals("BENEFITS", value(master, 21, 1).getString("stringValue"));
        assertTrue(batch.stream(DataArray::getObject).anyMatch(request -> request.optObject("updateSheetProperties")
                .map(update -> update.getObject("properties")).filter(properties ->
                        "仕訳帳".equals(titles.get(properties.getInt("sheetId"))))
                .map(properties -> properties.getObject("gridProperties"))
                .filter(grid -> grid.getBoolean("hideGridlines") && grid.getInt("frozenRowCount") == 3).isPresent()));
        assertTrue(batch.stream(DataArray::getObject).anyMatch(request -> request.optObject("addConditionalFormatRule")
                .filter(format -> format.toString().contains("合計")).isPresent()));
    }

    @Test
    void makesNoRequestsForAlreadyPresentTabNames() {
        SpreadsheetLayout layout = new SpreadsheetLayout(DataObject.fromJson("""
                {"sheets":[{"properties":{"sheetId":1,"title":"入力画面"}},
                           {"properties":{"sheetId":2,"title":"仕訳帳"}},
                           {"properties":{"sheetId":3,"title":"貸借対照表"}},
                           {"properties":{"sheetId":4,"title":"支出推移表"}},
                           {"properties":{"sheetId":5,"title":"科目マスタ"}}]}
                """));
        assertTrue(SpreadsheetInitializer.requests(layout, "bot@example.invalid").isEmpty());
    }

    @Test
    void addsReadOnlyInstructionsWithBothScriptFilesAndFindsAnExistingTab() throws Exception {
        DataObject spreadsheet = DataObject.fromJson("""
                {"sheets":[{"properties":{"sheetId":1,"title":"入力画面"}}]}
                """);
        int sheetId = SpreadsheetInstructions.availableSheetId(spreadsheet);
        assertEquals(2, sheetId);
        DataArray batch = SpreadsheetInstructions.requests(sheetId, "bot@example.invalid");
        assertEquals("手順", batch.getObject(0).getObject("addSheet").getObject("properties").getString("title"));
        DataArray rows = batch.getObject(1).getObject("updateCells").getArray("rows");
        assertEquals("Code.gs", value(rows, 9, 1).getString("stringValue"));
        assertTrue(value(rows, 9, 2).getString("stringValue").contains("function kkbotRegister_"));
        assertEquals("openid", DataObject.fromJson(value(rows, 10, 2).getString("stringValue"))
                .getArray("oauthScopes").getString(0));
        assertTrue(batch.getObject(2).getObject("addProtectedRange").getObject("protectedRange")
                .getArray("unprotectedRanges").isEmpty());
        spreadsheet.getArray("sheets").add(DataObject.fromJson("""
                {"properties":{"sheetId":2,"title":"手順"}}
                """));
        assertEquals(-1, SpreadsheetInstructions.availableSheetId(spreadsheet));
    }

    private static DataObject value(DataArray rows, int row, int column) {
        return rows.getObject(row - 1).getArray("values").getObject(column - 1).getObject("userEnteredValue");
    }
}
