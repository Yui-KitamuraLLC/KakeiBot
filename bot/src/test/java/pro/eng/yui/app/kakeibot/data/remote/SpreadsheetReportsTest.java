package pro.eng.yui.app.kakeibot.data.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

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
        DataArray ranges = DataArray.fromJson("[{},{},{},{}]");
        DataArray requests = SpreadsheetReports.requests(TABS, ranges);
        assertEquals(4, requests.length());
        assertEquals(8, column(requests, 0));
        assertEquals(0, column(requests, 1));
        assertEquals(5, column(requests, 2));
        assertEquals(0, column(requests, 3));
        assertEquals(4, SpreadsheetReports.anchors().size());
        for (int index = 0; index < requests.length(); index++) {
            String formula = formula(requests, index);
            assertTrue(formula.startsWith("=LET("));
            assertBalancedDelimiters(formula);
            ranges.getObject(index).put("values", DataArray.empty().add(DataArray.empty().add(formula)));
        }
        assertTrue(formula(requests, 3).contains("sort") || formula(requests, 3).contains("SORT("));
        assertTrue(SpreadsheetReports.requests(TABS, ranges).isEmpty());
    }

    @Test
    void preservesOccupiedReportRegionsAndDetectsCalculationErrors() {
        DataArray occupied = DataArray.fromJson("""
                [{},{"values":[["既存の集計"]]}, {}, {}]
                """);
        var conflict = assertThrows(SpreadsheetReports.Conflict.class,
                () -> SpreadsheetReports.requests(TABS, occupied));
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
        assertEquals("'仕訳帳'!A1", SpreadsheetReports.ranges(tabs).get(0));
        DataArray requests = SpreadsheetReports.requests(tabs, DataArray.fromJson("""
                [{"values":[["From"]]}, {}, {}, {}]
                """));
        assertEquals("ROWS", requests.getObject(0).getObject("appendDimension").getString("dimension"));
        assertEquals(8, requests.getObject(1).getObject("appendDimension").getInt("length"));
        assertEquals(8, column(requests, 2));
        assertEquals(2000, SpreadsheetReports.rowCapacity(250));
    }

    private static int column(DataArray requests, int index) {
        return requests.getObject(index).getObject("updateCells").getObject("start").getInt("columnIndex");
    }

    private static String formula(DataArray requests, int index) {
        DataObject cell = requests.getObject(index).getObject("updateCells").getArray("rows").getObject(0)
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
