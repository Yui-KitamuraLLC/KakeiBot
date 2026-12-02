package pro.eng.yui.app.kakeibot.data.remote;

import java.util.HashSet;
import java.util.Set;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;

final class SpreadsheetInitializer {
    private SpreadsheetInitializer() {
    }

    static DataArray requests(SpreadsheetLayout layout, String editor) {
        Set<Integer> usedIds = new HashSet<>(layout.usedSheetIds());
        DataArray requests = DataArray.empty();
        int sheetId = 0;
        for (SpreadsheetLayout.SheetSpec spec : layout.missingSheets()) {
            do {
                sheetId++;
            } while (!usedIds.add(sheetId));
            addTab(requests, sheetId, spec.title(), cells(spec), editableRanges(spec, sheetId), editor);
            SpreadsheetStyle.apply(requests, sheetId, spec.title());
        }
        return requests;
    }

    private static Object[][] cells(SpreadsheetLayout.SheetSpec spec) {
        boolean master = SpreadsheetLayout.MASTER_NAME.equals(spec.title());
        boolean input = SpreadsheetLayout.INPUT_NAME.equals(spec.title());
        int rowCount = master ? MasterAccount.PRESETS.size() + 1 : input ? 32 : spec.minimumRows();
        Object[][] cells = new Object[rowCount][spec.minimumColumns()];
        for (int column = 0; column < spec.headers().size(); column++) {
            cells[spec.headerRow() - 1][column] = spec.headers().get(column);
        }
        for (SpreadsheetLayout.Label label : spec.labels()) {
            cells[label.rowIndex()][label.columnIndex()] = label.text();
        }
        if (input) {
            cells[29][1] = "費目・収入科目は取引の分類、支払元・入金先はお金が出入りする口座です。";
            cells[30][1] = "支払先・入金元は任意の相手先情報で、メモに含めます。";
            cells[31][1] = "訂正では元の取引種別に合う科目・口座を指定します。";
        }
        if (master) {
            for (int index = 0; index < MasterAccount.PRESETS.size(); index++) {
                MasterAccount preset = MasterAccount.PRESETS.get(index);
                cells[index + 1] = new Object[] {preset.id(), preset.name(),
                        preset.kind().classification().label(), preset.kind().label(), preset.enabled()};
            }
        }
        return cells;
    }

    static void addTab(DataArray requests, int sheetId, String title, Object[][] cells,
                       DataArray exceptions, String editor) {
        addTab(requests, DataObject.empty().put("sheetId", sheetId).put("title", title), cells, exceptions, editor);
    }

    static void addHiddenLedger(DataArray requests, int sheetId, int rows, String editor) {
        Object[][] cells = {{SpreadsheetReports.LEDGER_MARKER}, {},
                SpreadsheetLayout.JOURNAL_HEADERS.toArray(String[]::new)};
        addHiddenTab(requests, sheetId, SpreadsheetReports.LEDGER_TITLE, rows, SpreadsheetLayout.JOURNAL_HEADERS.size(),
                cells, editor);
    }

    static void addHiddenTab(DataArray requests, int sheetId, String title, int rows, int columns,
                             Object[][] cells, String editor) {
        DataObject properties = DataObject.empty().put("sheetId", sheetId).put("title", title)
                .put("hidden", true).put("gridProperties", DataObject.empty().put("rowCount", rows).put("columnCount", columns));
        addTab(requests, properties, cells, DataArray.empty(), editor);
    }

    private static void addTab(DataArray requests, DataObject properties, Object[][] cells,
                               DataArray exceptions, String editor) {
        int sheetId = properties.getInt("sheetId");
        requests.add(DataObject.empty().put("addSheet", DataObject.empty().put("properties", properties)));
        requests.add(DataObject.empty().put("updateCells", updateCells(cells, sheetId)));
        DataObject protection = DataObject.empty().put("range", DataObject.empty().put("sheetId", sheetId))
                .put("warningOnly", false).put("unprotectedRanges", exceptions)
                .put("editors", DataObject.empty().put("users", DataArray.empty().add(editor)));
        requests.add(DataObject.empty().put("addProtectedRange",
                DataObject.empty().put("protectedRange", protection)));
    }

    private static DataObject updateCells(Object[][] cells, int sheetId) {
        DataArray rows = DataArray.empty();
        for (Object[] row : cells) {
            DataArray values = DataArray.empty();
            for (Object value : row) {
                DataObject cell = DataObject.empty();
                if (value instanceof String text && !text.isEmpty()) {
                    cell.put("userEnteredValue", DataObject.empty().put("stringValue", text));
                } else if (value instanceof Formula formula) {
                    cell.put("userEnteredValue", DataObject.empty().put("formulaValue", formula.value()));
                } else if (value instanceof Boolean enabled) {
                    cell.put("userEnteredValue", DataObject.empty().put("boolValue", enabled));
                }
                values.add(cell);
            }
            rows.add(DataObject.empty().put("values", values));
        }
        return DataObject.empty()
                .put("start", DataObject.empty().put("sheetId", sheetId).put("rowIndex", 0).put("columnIndex", 0))
                .put("rows", rows).put("fields", "userEnteredValue");
    }

    record Formula(String value) {}

    private static DataArray editableRanges(SpreadsheetLayout.SheetSpec spec, int sheetId) {
        DataArray exceptions = DataArray.empty();
        for (SpreadsheetLayout.GridRange range : spec.editable()) {
            exceptions.add(DataObject.empty().put("sheetId", sheetId)
                    .put("startRowIndex", range.startRow()).put("endRowIndex", range.endRow())
                    .put("startColumnIndex", range.startColumn()).put("endColumnIndex", range.endColumn()));
        }
        return exceptions;
    }
}
