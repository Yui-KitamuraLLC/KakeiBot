package pro.eng.yui.app.kakeibot.data.remote;

import java.util.stream.Collectors;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

final class SpreadsheetStyle {
    private static final int NAVY = 0x24465F;
    private static final int PALE_BLUE = 0xEAF1F6;
    private static final int LIGHT_GRAY = 0xF4F6F8;
    private static final int CREAM = 0xFFF3D6;
    private static final int INK = 0x1F2C3A;
    private static final int WHITE = 0xFFFFFF;
    private static final String DAY = "yyyy-mm-dd";
    private static final String YEN = "#,##0;[Red]-#,##0;0";

    private SpreadsheetStyle() {}

    static void apply(DataArray requests, int id, String title) {
        switch (title) {
            case "入力画面" -> input(requests, id);
            case "仕訳帳" -> {
                report(requests, id, 3, 123, 103, 121, 121, 100, 206, 142);
                stripe(requests, id, 3, 0, 7);
                applyDateColumn(requests, id);
                number(requests, id, 3, -1, 4, 5, "NUMBER", YEN);
            }
            case "貸借対照表" -> {
                report(requests, id, 0, 83, 130, 99, 130, 24, 83, 150, 115);
                header(requests, id, 1, 0, 4);
                header(requests, id, 1, 5, 8);
                format(requests, id, 2, 3, 4, 5, fill(WHITE));
                merge(requests, id, 1, 0, 4);
                merge(requests, id, 1, 5, 8);
                stripe(requests, id, 3, 0, 4);
                stripe(requests, id, 3, 5, 8);
                highlight(requests, id, 3, 0, 4, "=$A4=\"資産合計\"");
                highlight(requests, id, 3, 5, 8, "=REGEXMATCH($F4,\"合計|純資産\")");
                number(requests, id, 3, -1, 2, 4, "NUMBER", YEN);
                number(requests, id, 3, -1, 7, 8, "NUMBER", YEN);
            }
            case "支出推移表" -> {
                report(requests, id, 0, 101, 119, 132, 115, 115, 109);
                filters(requests, id, 4, 5, false);
                stripe(requests, id, 3, 0, 6);
                highlight(requests, id, 3, 0, 6, "=OR($B4=\"月\",$B4=\"合計\")");
                number(requests, id, 3, -1, 3, 6, "NUMBER", YEN);
            }
            case "科目マスタ" -> {
                sheet(requests, id, 1, 196, 172, 93, 117, 88);
                header(requests, id, 0, 0, 5);
                dimension(requests, id, "ROWS", 0, 1, 33);
                dimension(requests, id, "ROWS", 1, 21, 28);
                stripe(requests, id, 1, 0, 5);
            }
            default -> {}
        }
    }

    static void applyReceiptColumn(DataArray requests, int id) {
        header(requests, id, 2, 7, 8);
        dimension(requests, id, "COLUMNS", 7, 8, 155);
        stripe(requests, id, 3, 7, 8);
    }

    private static void input(DataArray requests, int id) {
        sheet(requests, id, 0, 30, 75, 198, 214, 78, 30);
        dimension(requests, id, "ROWS", 1, 32, 27);
        for (int row : new int[]{7, 14, 20, 28}) {
            dimension(requests, id, "ROWS", row, row + 1, 15);
        }
        for (int[] block : new int[][]{{1, 7}, {8, 14}, {15, 20}, {21, 28}}) {
            int start = block[0];
            int end = block[1];
            format(requests, id, start, start + 1, 1, 2,
                    fill(PALE_BLUE).put("textFormat", text(NAVY, 12, true)).put("horizontalAlignment", "CENTER"));
            format(requests, id, start, end, 2, 3, fill(LIGHT_GRAY));
            format(requests, id, start, end, 3, 4, editable());
            header(requests, id, end - 1, 4, 5);
            if (start != 21) {
                number(requests, id, start, start + 1, 3, 4, "DATE", DAY);
            }
            int amount = start == 21 ? 23 : start + 1;
            number(requests, id, amount, amount + 1, 3, 4, "NUMBER", YEN);
        }
        for (int row = 29; row < 32; row++) {
            merge(requests, id, row, 1, 5);
            format(requests, id, row, row + 1, 1, 5, DataObject.empty().put("textFormat", text(0x526372, 9, false)));
        }
    }

    private static void report(DataArray requests, int id, int freeze, int... widths) {
        sheet(requests, id, freeze, widths);
        dimension(requests, id, "ROWS", 0, 3, 33);
        dimension(requests, id, "ROWS", 3, widths.length == 8 ? 9 : 40, 28);
        if (widths.length != 8) {
            dimension(requests, id, "ROWS", 1, 2, 13);
        }
        header(requests, id, 2, 0, widths.length);
        filters(requests, id, 0, 1, true);
        filters(requests, id, 2, 3, true);
    }

    private static void sheet(DataArray requests, int id, int freeze, int... widths) {
        DataObject properties = DataObject.empty().put("sheetId", id).put("gridProperties",
                DataObject.empty().put("hideGridlines", true).put("frozenRowCount", freeze));
        requests.add(DataObject.empty().put("updateSheetProperties", DataObject.empty().put("properties", properties)
                .put("fields", "gridProperties.hideGridlines,gridProperties.frozenRowCount")));
        for (int column = 0; column < widths.length; column++) {
            dimension(requests, id, "COLUMNS", column, column + 1, widths[column]);
        }
        format(requests, id, 0, -1, 0, widths.length, DataObject.empty()
                .put("textFormat", text(INK, 10, false)).put("verticalAlignment", "MIDDLE"));
    }

    static void applyDateColumn(DataArray requests, int id) {
        number(requests, id, 3, -1, 1, 2, "DATE", DAY);
    }

    private static void filters(DataArray requests, int id, int label, int input, boolean isDate) {
        format(requests, id, 0, 1, label, label + 1, fill(LIGHT_GRAY).put("horizontalAlignment", "CENTER"));
        format(requests, id, 0, 1, input, input + 1, editable().put("horizontalAlignment", "CENTER"));
        if (isDate) {
            number(requests, id, 0, 1, input, input + 1, "DATE", DAY);
        }
    }

    private static void header(DataArray requests, int id, int row, int first, int end) {
        format(requests, id, row, row + 1, first, end,
                fill(NAVY).put("textFormat", text(WHITE, 10, true)).put("horizontalAlignment", "CENTER"));
    }

    private static DataObject editable() {
        DataObject borders = DataObject.empty();
        for (String edge : new String[]{"top", "bottom", "left", "right"}) {
            borders.put(edge, DataObject.empty().put("style", "SOLID").put("colorStyle", color(0xDFC99A)));
        }
        return fill(CREAM).put("borders", borders);
    }

    private static void stripe(DataArray requests, int id, int row, int from, int to) {
        rule(requests, id, row, from, to, "=AND(MOD(ROW(),2)=0,$" + (char) ('A' + from) + (row + 1) + "<>\"\")",
                fill(LIGHT_GRAY));
    }

    private static void highlight(DataArray requests, int id, int row, int from, int to, String formula) {
        rule(requests, id, row, from, to, formula, fill(PALE_BLUE).put("textFormat",
                DataObject.empty().put("bold", true).put("foregroundColorStyle", color(NAVY))));
    }

    private static void rule(DataArray requests, int id, int row, int from, int to, String formula, DataObject format) {
        DataObject condition = DataObject.empty().put("type", "CUSTOM_FORMULA")
                .put("values", DataArray.empty().add(DataObject.empty().put("userEnteredValue", formula)));
        DataObject rule = DataObject.empty().put("ranges", DataArray.empty().add(grid(id, row, -1, from, to)))
                .put("booleanRule", DataObject.empty().put("condition", condition).put("format", format));
        requests.add(DataObject.empty().put("addConditionalFormatRule", DataObject.empty().put("rule", rule).put("index", 0)));
    }

    private static void number(DataArray requests, int id, int row, int end, int from, int to, String type, String pattern) {
        format(requests, id, row, end, from, to,
                DataObject.empty().put("numberFormat", DataObject.empty().put("type", type).put("pattern", pattern)));
    }

    private static void format(DataArray requests, int id, int row, int end, int from, int to, DataObject format) {
        String fields = format.toMap().keySet().stream().map("userEnteredFormat."::concat).collect(Collectors.joining(","));
        requests.add(DataObject.empty().put("repeatCell", DataObject.empty().put("range", grid(id, row, end, from, to))
                .put("cell", DataObject.empty().put("userEnteredFormat", format)).put("fields", fields)));
    }

    private static void merge(DataArray requests, int id, int row, int from, int to) {
        requests.add(DataObject.empty().put("mergeCells", DataObject.empty().put("range", grid(id, row, row + 1, from, to))
                .put("mergeType", "MERGE_ALL")));
    }

    private static void dimension(DataArray requests, int id, String dimension, int start, int end, int pixels) {
        DataObject range = DataObject.empty().put("sheetId", id).put("dimension", dimension)
                .put("startIndex", start).put("endIndex", end);
        requests.add(DataObject.empty().put("updateDimensionProperties", DataObject.empty().put("range", range)
                .put("properties", DataObject.empty().put("pixelSize", pixels)).put("fields", "pixelSize")));
    }

    private static DataObject grid(int id, int row, int end, int from, int to) {
        DataObject range = DataObject.empty().put("sheetId", id).put("startRowIndex", row)
                .put("startColumnIndex", from).put("endColumnIndex", to);
        return end < 0 ? range : range.put("endRowIndex", end);
    }

    private static DataObject fill(int rgb) {
        return DataObject.empty().put("backgroundColorStyle", color(rgb));
    }

    private static DataObject text(int rgb, int size, boolean bold) {
        return DataObject.empty().put("foregroundColorStyle", color(rgb)).put("fontFamily", "Meiryo")
                .put("fontSize", size).put("bold", bold);
    }

    private static DataObject color(int rgb) {
        return DataObject.empty().put("rgbColor", DataObject.empty()
                .put("red", ((rgb >> 16) & 255) / 255.0).put("green", ((rgb >> 8) & 255) / 255.0).put("blue", (rgb & 255) / 255.0));
    }
}
