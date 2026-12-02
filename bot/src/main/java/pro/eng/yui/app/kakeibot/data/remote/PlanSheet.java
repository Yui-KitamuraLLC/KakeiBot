package pro.eng.yui.app.kakeibot.data.remote;

import java.io.IOException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import pro.eng.yui.app.kakeibot.domain.model.Plan;
import pro.eng.yui.app.kakeibot.domain.model.PlanDate;

public final class PlanSheet {
    private static final String TITLE = "支払・入金予定";
    static final List<String> HEADERS = List.of("予定ID", "種別", "日付指定", "日付固定", "支払内容", "収入科目ID",
            "収入科目名", "予定金額", "メモ", "単発支払済", "単発通知済", "繰り返し開始日",
            "支払済の期限", "通知済の期限", "更新ID");
    private static final String RANGE = GoogleSheets.encode("'" + TITLE + "'!A:O");
    private static final String CELLS = "userEnteredValue";

    private final GoogleSheets sheets;

    public PlanSheet(GoogleSheets sheets) {
        this.sheets = sheets;
    }

    public Session open(String id, LegacyPlans legacy) throws IOException, InterruptedException {
        String url = GoogleSheets.SHEETS_URL + id;
        GoogleSheets.Access writer = GoogleSheets.access(GoogleSheets.WRITE_SCOPE);
        String token = writer.token();
        var tabs = sheets.readTabs(url, token);
        var tab = tabs.get(TITLE);
        if (tab != null) {
            DataArray rows = sheets.read(url + "/values/" + RANGE + "?valueRenderOption=UNFORMATTED_VALUE", token)
                    .optArray("values").orElseGet(DataArray::empty);
            return new Session(url, token, tab.id(), readRows(rows));
        }

        Map<String, Plan> imported = legacy.load();
        Set<Integer> used = new HashSet<>();
        tabs.values().forEach(existing -> used.add(existing.id()));
        int sheetId = 1;
        while (used.contains(sheetId)) {
            sheetId++;
        }
        DataObject grid = DataObject.empty().put("rowCount", Math.max(1000, imported.size() + 1))
                .put("columnCount", HEADERS.size()).put("frozenRowCount", 1);
        DataObject properties = DataObject.empty().put("title", TITLE).put("sheetId", sheetId)
                .put("gridProperties", grid);
        DataArray initial = DataArray.empty().add(row(HEADERS));
        Map<String, Entry> entries = new LinkedHashMap<>();
        for (Plan plan : imported.values()) {
            entries.put(plan.id(), new Entry(initial.length(), plan));
            initial.add(row(values(plan)));
        }
        DataObject protection = DataObject.empty().put("range", DataObject.empty().put("sheetId", sheetId))
                .put("warningOnly", false)
                .put("editors", DataObject.empty().put("users", DataArray.empty().add(writer.email())));
        write(url, token, DataArray.empty()
                .add(DataObject.empty().put("addSheet", DataObject.empty().put("properties", properties)))
                .add(update(sheetId, 0, initial))
                .add(DataObject.empty().put("addProtectedRange",
                        DataObject.empty().put("protectedRange", protection))));
        return new Session(url, token, sheetId, entries);
    }

    static Map<String, Entry> readRows(DataArray rows) throws IOException {
        Map<String, Entry> plans = new LinkedHashMap<>();
        try {
            if (rows.isEmpty() || !rows.getArray(0).toList().equals(HEADERS)) {
                throw new IllegalArgumentException("Unexpected plan header.");
            }
            for (int index = 1; index < rows.length(); index++) {
                DataArray row = rows.getArray(index);
                if (row.toList().stream().allMatch(""::equals)) {
                    continue;
                }
                String id = row.getString(0);
                String revision = row.getString(14);
                String date = row.getString(2);
                String start = row.getString(11, "");
                if (PlanDate.parse(date).once() == null) {
                    LocalDate.parse(start);
                }
                Plan.Details details = new Plan.Details(date, row.getBoolean(3), row.getString(4, ""),
                        row.getString(5, ""), row.getString(6, ""), row.getLong(7), row.getString(8, ""));
                Plan plan = new Plan(id, Plan.Type.valueOf(row.getString(1)), details, row.getBoolean(9),
                        row.getBoolean(10), revision, start, dates(row.getString(12, "")), dates(row.getString(13, "")));
                if (id.isBlank() || revision.isBlank() || plans.putIfAbsent(id, new Entry(index, plan)) != null) {
                    throw new IllegalArgumentException("Missing or duplicate plan ID.");
                }
            }
        } catch (RuntimeException invalid) {
            throw new IOException("「支払・入金予定」の列または値を確認してください。", invalid);
        }
        return plans;
    }

    private static Set<String> dates(String value) {
        if (value.isEmpty()) {
            return Set.of();
        }
        Set<String> dates = Set.of(value.split(",", -1));
        dates.forEach(LocalDate::parse);
        return dates;
    }

    static List<Object> values(Plan plan) {
        Plan.Details details = plan.details();
        return List.of(plan.id(), plan.type().name(), details.date(), details.fixedDate(), details.title(),
                details.category(), details.categoryName(), details.amount(), details.memo(), plan.paid(),
                plan.alerted(), plan.startsOn(), String.join(",", new TreeSet<>(plan.paidDates())),
                String.join(",", new TreeSet<>(plan.alertedDates())), plan.revision());
    }

    private static DataObject row(List<?> values) {
        DataArray cells = DataArray.empty();
        for (Object value : values) {
            String field = switch (value) {
                case Number number -> "numberValue";
                case Boolean bool -> "boolValue";
                default -> "stringValue";
            };
            cells.add(DataObject.empty().put(CELLS, DataObject.empty().put(field, value)));
        }
        return DataObject.empty().put("values", cells);
    }

    private static DataObject update(int sheetId, int index, DataArray rows) {
        return DataObject.empty().put("updateCells", DataObject.empty()
                .put("start", DataObject.empty().put("sheetId", sheetId).put("rowIndex", index).put("columnIndex", 0))
                .put("fields", CELLS).put("rows", rows));
    }

    private void write(String url, String token, DataArray requests) throws IOException, InterruptedException {
        if (sheets.batchUpdate(url, token, requests) != 200) {
            throw new IOException("「支払・入金予定」に保存できませんでした。Bot の編集権限を確認してください。");
        }
    }

    @FunctionalInterface
    public interface LegacyPlans {
        Map<String, Plan> load() throws IOException;
    }

    record Entry(int index, Plan plan) {}

    public final class Session {
        private final String url;
        private final String token;
        private final int sheetId;
        private final Map<String, Entry> entries;

        private Session(String url, String token, int sheetId, Map<String, Entry> entries) {
            this.url = url;
            this.token = token;
            this.sheetId = sheetId;
            this.entries = entries;
        }

        public Map<String, Plan> plans() {
            Map<String, Plan> plans = new LinkedHashMap<>();
            entries.forEach((id, entry) -> plans.put(id, entry.plan()));
            return plans;
        }

        public void save(String id, Plan plan) throws IOException, InterruptedException {
            Entry existing = entries.get(id);
            DataObject request;
            if (existing == null) {
                request = DataObject.empty().put("appendCells", DataObject.empty().put("sheetId", sheetId)
                        .put("fields", CELLS).put("rows", DataArray.empty().add(row(values(plan)))));
            } else if (plan != null) {
                request = update(sheetId, existing.index(), DataArray.empty().add(row(values(plan))));
            } else {
                DataObject range = DataObject.empty().put("sheetId", sheetId).put("startRowIndex", existing.index())
                        .put("endRowIndex", existing.index() + 1).put("startColumnIndex", 0)
                        .put("endColumnIndex", HEADERS.size());
                request = DataObject.empty().put("updateCells", DataObject.empty()
                        .put("range", range).put("fields", CELLS).put("rows", DataArray.empty()));
            }
            write(url, token, DataArray.empty().add(request));
        }
    }
}
