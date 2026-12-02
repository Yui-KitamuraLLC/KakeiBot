package pro.eng.yui.app.kakeibot.data.remote;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

final class SpreadsheetLayout {
    static final String INPUT_NAME = "入力画面";
    static final String MASTER_NAME = "科目マスタ";
    static final List<String> MASTER_HEADERS = List.of("科目ID", "科目名", "分類", "区分", "有効");
    static final String JOURNAL_NAME = "仕訳帳";
    static final String RECEIPT_HEADER = "レシート画像";
    static final List<String> JOURNAL_HEADERS = List.of("取引ID", "取引日", "借方科目", "貸方科目", "金額", "メモ", "入力元",
            RECEIPT_HEADER);

    static boolean journalHeadersMatch(List<?> values) {
        return values.equals(JOURNAL_HEADERS) || values.equals(JOURNAL_HEADERS.subList(0, 7));
    }
    private static final Set<GridRange> REPORT_INPUT = Set.of(
            new GridRange(0, 1, 1, 2), new GridRange(0, 1, 3, 4));
    private static final Set<GridRange> TREND_INPUT = Set.of(
            new GridRange(0, 1, 1, 2), new GridRange(0, 1, 3, 4), new GridRange(0, 1, 5, 6));
    private static final List<Label> DATE_LABELS = List.of(new Label("A1", "From"), new Label("C1", "To"));
    private static final List<SheetSpec> SHEETS = List.of(
            new SheetSpec(INPUT_NAME, 0, List.of(),
                    inputLabels(),
                    Set.of(new GridRange(1, 7, 3, 4), new GridRange(8, 14, 3, 4),
                            new GridRange(15, 20, 3, 4), new GridRange(21, 28, 3, 4)),
                    "D2:D7、D9:D14、D16:D20、D22:D28"),
            new SheetSpec(JOURNAL_NAME, 3, JOURNAL_HEADERS,
                    DATE_LABELS, REPORT_INPUT, "B1 と D1"),
            new SheetSpec("貸借対照表", 3, List.of("区分", "科目", "残高", "期間増減", "", "区分", "科目", "残高"),
                    List.of(new Label("A1", "From"), new Label("C1", "To"),
                            new Label("A2", "借方（資産）"), new Label("F2", "貸方（負債・純資産）")),
                    REPORT_INPUT, "B1 と D1"),
            new SheetSpec("支出推移表", 3, List.of("月", "集計区分", "科目", "収入", "支出", "差引"),
                    List.of(new Label("A1", "From"), new Label("C1", "To"), new Label("E1", "科目")),
                    TREND_INPUT, "B1、D1、F1"),
            new SheetSpec(MASTER_NAME, 1, MASTER_HEADERS, List.of(), Set.of(), ""));

    private final List<String> problems = new ArrayList<>();
    private final List<ValueCheck> checks = new ArrayList<>();
    private final List<SheetSpec> missingSheets = new ArrayList<>();
    private final Set<Integer> usedSheetIds = new HashSet<>();

    private static List<Label> inputLabels() {
        List<Label> labels = new ArrayList<>();
        addInputBlock(labels, 2, "支出", "日付", "金額", "費目", "支払元", "支払先（任意）", "メモ");
        addInputBlock(labels, 9, "収入", "日付", "金額", "収入科目", "入金先", "入金元（任意）", "メモ");
        addInputBlock(labels, 16, "振替", "日付", "金額", "引出し元", "払込み先", "メモ");
        addInputBlock(labels, 22, "修正", "取引ID", "操作", "訂正後金額", "訂正後科目",
                "訂正後支払元・引出し元", "訂正後入金先・払込み先", "訂正後メモ");
        return List.copyOf(labels);
    }

    private static void addInputBlock(List<Label> labels, int row, String title, String... fields) {
        labels.add(new Label("B" + row, title));
        for (int index = 0; index < fields.length; index++) {
            labels.add(new Label("C" + (row + index), fields[index]));
        }
        labels.add(new Label("E" + (row + fields.length - 1), "登録"));
    }

    SpreadsheetLayout(DataObject spreadsheet) {
        Map<String, DataObject> sheets = new HashMap<>();
        spreadsheet.optArray("sheets").orElseGet(DataArray::empty).stream(DataArray::getObject).forEach(sheet -> {
            DataObject properties = sheet.getObject("properties");
            sheets.put(properties.getString("title"), sheet);
            usedSheetIds.add(properties.getInt("sheetId", 0));
        });

        for (SheetSpec spec : SHEETS) {
            DataObject sheet = sheets.get(spec.title());
            if (sheet == null) {
                missingSheets.add(spec);
                continue;
            }
            DataObject properties = sheet.getObject("properties");
            DataObject grid = properties.optObject("gridProperties").orElseGet(DataObject::empty);
            int minimumColumns = JOURNAL_NAME.equals(spec.title()) ? 7 : spec.minimumColumns();
            if (!properties.getString("sheetType", "GRID").equals("GRID")
                    || grid.getInt("columnCount", 0) < minimumColumns
                    || grid.getInt("rowCount", 0) < spec.minimumRows()) {
                problems.add("「" + spec.title() + "」には " + spec.minimumRows()
                        + " 行・" + minimumColumns + " 列以上のグリッドが必要です。");
                continue;
            }
            checkProtection(spec, sheet);
            if (!spec.headers().isEmpty()) {
                checks.add(new ValueCheck(spec.title(), spec.headerRow() + ":" + spec.headerRow(), spec.headers()));
            }
            for (Label label : spec.labels()) {
                checks.add(new ValueCheck(spec.title(), label.cell(), List.of(label.text())));
            }
        }
    }

    List<String> ranges() {
        return checks.stream().map(check -> "'" + check.sheet() + "'!" + check.address()).toList();
    }

    List<SheetSpec> missingSheets() {
        return List.copyOf(missingSheets);
    }

    Set<Integer> usedSheetIds() {
        return Set.copyOf(usedSheetIds);
    }

    String result(DataArray valueRanges) {
        List<String> findings = new ArrayList<>(existingFindings(valueRanges));
        missingSheets.forEach(spec -> findings.add("「" + spec.title() + "」がありません。"));
        return summarize(findings);
    }

    List<String> existingFindings(DataArray valueRanges) {
        if (valueRanges.length() != checks.size()) {
            throw new IllegalArgumentException("Incorrect number of value ranges.");
        }
        List<String> findings = new ArrayList<>(problems);
        for (int index = 0; index < checks.size(); index++) {
            ValueCheck check = checks.get(index);
            DataArray rows = valueRanges.getObject(index).optArray("values").orElseGet(DataArray::empty);
            List<Object> values = rows.isEmpty() ? List.of() : rows.getArray(0).toList();
            boolean matches = check.expected().equals(JOURNAL_HEADERS)
                    ? journalHeadersMatch(values) : values.equals(check.expected());
            if (!matches) {
                findings.add("「" + check.sheet() + "」の " + check.address() + " を「"
                        + String.join(" / ", check.expected()) + "」にしてください。");
            }
        }
        return findings;
    }

    static String summarize(List<String> findings) {
        if (findings.isEmpty()) {
            return null;
        }
        int limit = 12;
        String summary = String.join("\n- ", findings.stream().limit(limit).toList());
        return "スプレッドシートの構成を確認してください。\n- " + summary
                + (findings.size() > limit ? "\nほか " + (findings.size() - limit) + " 件" : "");
    }

    private void checkProtection(SheetSpec spec, DataObject sheet) {
        List<DataObject> enforced = sheet.optArray("protectedRanges").orElseGet(DataArray::empty)
                .stream(DataArray::getObject)
                .filter(protection -> !protection.getBoolean("warningOnly", false))
                .toList();
        for (DataObject protection : enforced) {
            if (protection.optObject("range").map(GridRange::from).filter(GridRange::isWholeSheet).isEmpty()) {
                continue;
            }
            Set<GridRange> exceptions = protection.optArray("unprotectedRanges").orElseGet(DataArray::empty)
                    .stream(DataArray::getObject).map(GridRange::from).collect(Collectors.toSet());
            if (exceptions.equals(spec.editable()) && exceptions.stream().noneMatch(exception ->
                    enforced.stream().filter(other -> other != protection)
                            .flatMap(other -> other.optObject("range").stream())
                            .map(GridRange::from).anyMatch(exception::overlaps))) {
                return;
            }
        }
        String exceptions = spec.editable().isEmpty() ? "例外なし" : "例外は " + spec.editableLabel() + " のみ";
        problems.add("「" + spec.title() + "」をシート全体で保護してください（" + exceptions + "）。");
    }

    record SheetSpec(String title, int headerRow, List<String> headers, List<Label> labels,
                     Set<GridRange> editable, String editableLabel) {
        int minimumRows() {
            return editable.stream().mapToInt(GridRange::endRow).reduce(headerRow, Math::max);
        }

        int minimumColumns() {
            int labelColumns = labels.stream().mapToInt(label -> label.cell().charAt(0) - 'A' + 1)
                    .reduce(headers.size(), Math::max);
            return editable.stream().mapToInt(GridRange::endColumn).reduce(labelColumns, Math::max);
        }
    }

    record Label(String cell, String text) {
        int rowIndex() {
            return Integer.parseInt(cell.substring(1)) - 1;
        }

        int columnIndex() {
            return cell.charAt(0) - 'A';
        }
    }

    private record ValueCheck(String sheet, String address, List<String> expected) {}

    record GridRange(int startRow, int endRow, int startColumn, int endColumn) {
        private static final int UNBOUNDED = Integer.MAX_VALUE;

        static GridRange from(DataObject range) {
            return new GridRange(range.getInt("startRowIndex", 0), range.getInt("endRowIndex", UNBOUNDED),
                    range.getInt("startColumnIndex", 0), range.getInt("endColumnIndex", UNBOUNDED));
        }

        boolean isWholeSheet() {
            return startRow == 0 && startColumn == 0 && endRow == UNBOUNDED && endColumn == UNBOUNDED;
        }

        boolean overlaps(GridRange other) {
            return startRow < other.endRow && other.startRow < endRow
                    && startColumn < other.endColumn && other.startColumn < endColumn;
        }
    }
}
