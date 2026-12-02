package pro.eng.yui.app.kakeibot.data.remote;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import pro.eng.yui.app.kakeibot.domain.model.JournalEntry;

final class JournalRows {
    private static final LocalDate SHEETS_EPOCH = LocalDate.of(1899, 12, 30);

    private JournalRows() {}

    static Map<String, JournalEntry> read(DataArray rows) throws IOException {
        Map<String, JournalEntry> entries = new HashMap<>();
        try {
            if (rows.isEmpty() || !rows.getArray(0).toList().equals(SpreadsheetLayout.JOURNAL_HEADERS)) {
                throw new IllegalArgumentException("Unexpected journal header");
            }
            for (int index = 1; index < rows.length(); index++) {
                List<Object> values = rows.getArray(index).toList();
                if (values.stream().allMatch(""::equals)) {
                    continue;
                }
                String id = (String) values.get(0);
                JournalEntry entry = new JournalEntry(id, readDate(values.get(1)),
                        (String) values.get(2), (String) values.get(3),
                        new BigDecimal(values.get(4).toString()).longValueExact(),
                        (String) values.get(5), (String) values.get(6));
                if (!id.matches("(TRN|INI|FIX)-[0-9]{2}(0[1-9]|1[0-2])[0-9]{4}")
                        || entries.putIfAbsent(id, entry) != null) {
                    throw new IllegalArgumentException("Invalid or duplicate journal ID");
                }
            }
            return entries;
        } catch (RuntimeException failure) {
            throw new IOException("「仕訳帳」の見出し、取引ID、または取引内容を確認してください。", failure);
        }
    }

    private static LocalDate readDate(Object value) {
        if (value instanceof Number) {
            return SHEETS_EPOCH.plusDays(new BigDecimal(value.toString()).longValueExact());
        }
        return LocalDate.parse((String) value);
    }

    static DataObject append(int sheetId, JournalEntry entry) {
        DataArray cells = DataArray.empty();
        for (Object value : List.of(entry.id(), entry.date().toString(), entry.debit(), entry.credit(),
                entry.amount(), entry.memo(), entry.source())) {
            String field = value instanceof Number ? "numberValue" : "stringValue";
            cells.add(DataObject.empty().put("userEnteredValue", DataObject.empty().put(field, value)));
        }
        DataObject row = DataObject.empty().put("values", cells);
        return DataObject.empty().put("appendCells", DataObject.empty().put("sheetId", sheetId)
                .put("fields", "userEnteredValue").put("rows", DataArray.empty().add(row)));
    }
}
