package pro.eng.yui.app.kakeibot.data.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.HashMap;
import java.util.List;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.junit.jupiter.api.Test;

final class SpreadsheetReportsTest {
    private static final Map<String, SpreadsheetReports.Tab> TABS = Map.of(
            "仕訳帳", new SpreadsheetReports.Tab(1, 1000, 26),
            "貸借対照表", new SpreadsheetReports.Tab(2, 1000, 26),
            "支出推移表", new SpreadsheetReports.Tab(3, 1000, 26));

    @Test
    void installsTheFourReportAnchorsAndRecognizesAnInstalledReport() throws Exception {
        DataArray ranges = DataArray.fromJson("[{},{},{},{},{},{}]");
        DataArray requests = SpreadsheetReports.requests(TABS, ranges, 1000, "bot@example.invalid");
        assertTrue(requests.getObject(0).getObject("addSheet").getObject("properties").getBoolean("hidden"));
        List<DataObject> formulas = formulas(requests);
        assertEquals(4, formulas.size());
        assertEquals(List.of(0, 0, 5, 0), formulas.stream()
                .map(request -> request.getObject("start").getInt("columnIndex")).toList());
        assertEquals(4, SpreadsheetReports.anchors().size());
        for (int index = 0; index < formulas.size(); index++) {
            String formula = formula(formulas.get(index));
            assertTrue(formula.startsWith("=LET("));
            assertBalancedDelimiters(formula);
            ranges.getObject(index).put("values", DataArray.empty().add(DataArray.empty().add(formula)));
        }
        String trend = formula(formulas.get(3));
        assertTrue(trend.contains("SORT(lines,1,TRUE,rank,TRUE,3,TRUE)"));
        assertFalse(trend.contains("1,3,4,5,6,7"));
        assertTrue(trend.contains("MAKEARRAY(ROWS(groups),6"));
        Map<String, SpreadsheetReports.Tab> installed = new HashMap<>(TABS);
        installed.put(SpreadsheetReports.LEDGER_TITLE, new SpreadsheetReports.Tab(4, 1000, 7));
        ranges.getObject(5).put("values", DataArray.empty().add(DataArray.empty().add(SpreadsheetReports.LEDGER_MARKER)));
        assertTrue(SpreadsheetReports.requests(installed, ranges, 1000, "bot@example.invalid").isEmpty());
    }

    @Test
    void preservesOccupiedReportRegionsAndDetectsCalculationErrors() {
        DataArray occupied = DataArray.fromJson("""
                [{},{"values":[["既存の集計"]]}, {}, {}, {}, {}]
                """);
        var conflict = assertThrows(SpreadsheetReports.Conflict.class,
                () -> SpreadsheetReports.requests(TABS, occupied, 1000, "bot@example.invalid"));
        assertTrue(conflict.getMessage().contains("貸借対照表"));
        DataArray error = DataArray.fromJson("""
                [{"properties":{"title":"支出推移表"},"data":[{"rowData":[{"values":[
                  {"effectiveValue":{"errorValue":{"type":"ERROR"}}}]}]}]}]
                """);
        assertThrows(JournalStore.ReportConflict.class, () -> SpreadsheetReports.checkErrors(error));
    }

    @Test
    void expandsLegacyGridsBeforeWritingTheJournalView() throws Exception {
        var tabs = Map.of("仕訳帳", new SpreadsheetReports.Tab(1, 100, 7),
                "貸借対照表", TABS.get("貸借対照表"), "支出推移表", TABS.get("支出推移表"));
        assertEquals("'仕訳帳'!A4:G", SpreadsheetReports.ranges(tabs).get(0));
        assertEquals("'仕訳帳'!A1", SpreadsheetReports.ranges(tabs).get(4));
        DataArray requests = SpreadsheetReports.requests(tabs, DataArray.fromJson("""
                [{}, {}, {}, {}, {"values":[["From"]]}, {}]
                """), 1000, "bot@example.invalid");
        assertEquals("ROWS", requests.getObject(3).getObject("appendDimension").getString("dimension"));
        assertEquals(2000, SpreadsheetReports.rowCapacity(250));
    }

    @Test
    void migratesLegacyRowsAndClearsOnlyTheManagedRightHandFormula() throws Exception {
        DataArray values = DataArray.fromJson("""
                [{"values":[["TRN-26120001","2026-12-02","FOOD","CASH",1200,"昼食","Discord"]]}, {}, {}, {}, {}, {}]
                """);
        String oldFormula = "=LET(reportversion,\"kakeibot-report-v1\",1)";
        values.getObject(3).put("values", DataArray.empty().add(DataArray.empty().add(oldFormula)));
        values.getObject(4).put("values", DataArray.empty().add(DataArray.empty().add(oldFormula)));
        DataArray requests = SpreadsheetReports.requests(TABS, values, 1000, "bot@example.invalid");
        var paste = requests.getObject(3).getObject("copyPaste");
        assertEquals("PASTE_VALUES", paste.getString("pasteType"));
        assertEquals(1, paste.getObject("source").getInt("sheetId"));
        assertEquals(4, paste.getObject("destination").getInt("sheetId"));
        assertEquals(7, requests.getObject(4).getObject("updateCells").getObject("range").getInt("endColumnIndex"));
        var legacy = requests.getObject(5).getObject("updateCells").getObject("range");
        assertEquals(8, legacy.getInt("startColumnIndex"));
        assertEquals(9, legacy.getInt("endColumnIndex"));
        assertTrue(formula(formulas(requests).getFirst()).contains("'仕訳原本'!A4:G"));

        values.getObject(4).put("values", DataArray.empty().add(DataArray.empty().add("=MYFORMULA()")));
        DataArray manual = SpreadsheetReports.requests(TABS, values, 1000, "bot@example.invalid");
        assertTrue(manual.stream(DataArray::getObject).noneMatch(item -> item.optObject("updateCells")
                .flatMap(update -> update.optObject("range"))
                .filter(range -> range.getInt("startColumnIndex") == 8).isPresent()));
    }

    @Test
    void refusesToMoveUnrecognizedEntriesOrReuseAnUnmanagedLedger() {
        DataArray values = DataArray.fromJson("""
                [{"values":[["手入力のメモ"]]}, {}, {}, {}, {}, {}]
                """);
        assertThrows(java.io.IOException.class,
                () -> SpreadsheetReports.requests(TABS, values, 1000, "bot@example.invalid"));
        Map<String, SpreadsheetReports.Tab> tabs = new HashMap<>(TABS);
        tabs.put(SpreadsheetReports.LEDGER_TITLE, new SpreadsheetReports.Tab(4, 1000, 7));
        assertThrows(SpreadsheetReports.Conflict.class,
                () -> SpreadsheetReports.requests(tabs, values, 1000, "bot@example.invalid"));
    }

    private static List<DataObject> formulas(DataArray requests) {
        return requests.stream(DataArray::getObject).flatMap(request -> request.optObject("updateCells").stream())
                .filter(update -> update.optObject("start").filter(start -> start.getInt("rowIndex") == 3).isPresent())
                .toList();
    }

    private static String formula(DataObject update) {
        DataObject cell = update.getArray("rows").getObject(0)
                .getArray("values").getObject(0);
        return cell.getObject("userEnteredValue").getString("formulaValue");
    }

    private static void assertBalancedDelimiters(String formula) {
        var delimiters = new java.util.ArrayDeque<Character>();
        boolean inString = false;
        for (char symbol : formula.toCharArray()) {
            if (symbol == '"') {
                inString = !inString;
            } else if (!inString && (symbol == '(' || symbol == '{')) {
                delimiters.push(symbol);
            } else if (!inString && (symbol == ')' || symbol == '}')) {
                assertTrue(!delimiters.isEmpty(), formula);
                assertEquals(symbol == ')' ? '(' : '{', delimiters.pop(), formula);
            }
        }
        assertTrue(!inString && delimiters.isEmpty(), formula);
    }
}
