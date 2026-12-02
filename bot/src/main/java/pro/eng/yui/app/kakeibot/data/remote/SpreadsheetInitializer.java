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
            requests.add(DataObject.empty().put("addSheet", DataObject.empty().put("properties",
                    DataObject.empty().put("sheetId", sheetId).put("title", spec.title()))));
            requests.add(DataObject.empty().put("updateCells", cells(spec, sheetId)));
            requests.add(DataObject.empty().put("addProtectedRange",
                    DataObject.empty().put("protectedRange", protection(spec, sheetId, editor))));
        }
        return requests;
    }

    private static DataObject cells(SpreadsheetLayout.SheetSpec spec, int sheetId) {
        boolean master = SpreadsheetLayout.MASTER_NAME.equals(spec.title());
        int rowCount = master ? MasterAccount.PRESETS.size() + 1 : spec.minimumRows();
        Object[][] cells = new Object[rowCount][spec.minimumColumns()];
        for (int column = 0; column < spec.headers().size(); column++) {
            cells[spec.headerRow() - 1][column] = spec.headers().get(column);
        }
        for (SpreadsheetLayout.Label label : spec.labels()) {
            cells[label.rowIndex()][label.columnIndex()] = label.text();
        }
        if (master) {
            for (int index = 0; index < MasterAccount.PRESETS.size(); index++) {
                MasterAccount preset = MasterAccount.PRESETS.get(index);
                cells[index + 1] = new Object[] {preset.id(), preset.name(),
                        preset.kind().classification().label(), preset.kind().label(), preset.enabled()};
            }
        }
        DataArray rows = DataArray.empty();
        for (Object[] row : cells) {
            DataArray values = DataArray.empty();
            for (Object value : row) {
                DataObject cell = DataObject.empty();
                if (value instanceof String text && !text.isEmpty()) {
                    cell.put("userEnteredValue", DataObject.empty().put("stringValue", text));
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

    private static DataObject protection(SpreadsheetLayout.SheetSpec spec, int sheetId, String editor) {
        DataArray exceptions = DataArray.empty();
        for (SpreadsheetLayout.GridRange range : spec.editable()) {
            exceptions.add(DataObject.empty().put("sheetId", sheetId)
                    .put("startRowIndex", range.startRow()).put("endRowIndex", range.endRow())
                    .put("startColumnIndex", range.startColumn()).put("endColumnIndex", range.endColumn()));
        }
        return DataObject.empty().put("range", DataObject.empty().put("sheetId", sheetId))
                .put("warningOnly", false).put("unprotectedRanges", exceptions)
                .put("editors", DataObject.empty().put("users", DataArray.empty().add(editor)));
    }
}
