package pro.eng.yui.app.kakeibot.discord;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.imageio.ImageIO;

import pro.eng.yui.app.kakeibot.domain.model.JournalReport;

import static java.math.BigInteger.ZERO;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification.ASSET;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification.EXPENSE;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification.REVENUE;

final class ViewReportImages {
    private static final int ROWS_PER_PAGE = 28;
    private static final int ROW_HEIGHT = 36;
    private static final int MARGIN = 28;
    private static final Color INK = new Color(0x172737);
    private static final Color HEADER = new Color(0x154650);
    private static final Color STRIPE = new Color(0xEEF4F6);
    private static final Font BODY = reportFont();

    private ViewReportImages() {}

    static List<Image> trend(JournalReport report, JournalInteractions.Period period) throws IOException {
        var rows = new ArrayList<List<String>>();
        for (var month : report.months()) {
            for (var line : month.movements()) {
                boolean income = line.account().kind().classification() == REVENUE;
                rows.add(List.of(month.month().toString(), line.account().name(),
                        income ? JournalInteractions.yen(line.amount()) : "", income ? "" : JournalInteractions.yen(line.amount()), ""));
            }
            BigInteger income = month.total(REVENUE);
            BigInteger expense = month.total(EXPENSE);
            rows.add(List.of(month.month().toString(), "月合計", JournalInteractions.yen(income), JournalInteractions.yen(expense), JournalInteractions.yen(income.subtract(expense))));
        }
        return table("支出推移表", "spending-trend", period.start() + " 〜 " + period.end(),
                List.of("年月", "科目", "収入", "支出", "差引"), rows);
    }

    static List<Image> balance(JournalReport report, JournalInteractions.Period period) throws IOException {
        var rows = new ArrayList<List<String>>();
        BigInteger assets = ZERO;
        BigInteger change = ZERO;
        BigInteger liabilities = ZERO;
        BigInteger liabilityChange = ZERO;
        for (var line : report.balances()) {
            if (line.account().kind().classification() == ASSET) {
                rows.add(List.of("資産", line.account().name(), JournalInteractions.yen(line.amount()), JournalInteractions.yen(line.change())));
                assets = assets.add(line.amount());
                change = change.add(line.change());
            }
        }
        rows.add(List.of("資産合計", "", JournalInteractions.yen(assets), JournalInteractions.yen(change)));
        for (var line : report.balances()) {
            if (line.account().kind().classification() != ASSET) {
                rows.add(List.of("負債", line.account().name(), JournalInteractions.yen(line.amount()), JournalInteractions.yen(line.change())));
                liabilities = liabilities.add(line.amount());
                liabilityChange = liabilityChange.add(line.change());
            }
        }
        rows.add(List.of("負債合計", "", JournalInteractions.yen(liabilities), JournalInteractions.yen(liabilityChange)));
        rows.add(List.of("純資産", "", JournalInteractions.yen(assets.subtract(liabilities)), ""));
        rows.add(List.of("負債・純資産合計", "", JournalInteractions.yen(assets), ""));
        return table("貸借対照表", "balance-sheet",
                period.end() + " 時点  ｜  増減の期間 " + period.start() + " 〜 " + period.end(),
                List.of("区分", "科目", "残高", "期間増減"), rows);
    }

    private static List<Image> table(String title, String filename, String subtitle, List<String> headers,
                                     List<List<String>> rows) throws IOException {
        if (rows.isEmpty()) {
            rows = List.of(List.of("該当なし", "", "", "", ""));
        }
        int[] widths = columnWidths(headers, rows);
        int pages = (rows.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE;
        var images = new ArrayList<Image>(pages);
        for (int page = 0; page < pages; page++) {
            int first = page * ROWS_PER_PAGE;
            String suffix = pages == 1 ? "" : "-" + (page + 1);
            String caption = pages == 1 ? subtitle : subtitle + "  ｜  " + (page + 1) + "/" + pages;
            var visible = rows.subList(first, Math.min(first + ROWS_PER_PAGE, rows.size()));
            images.add(new Image(filename + suffix + ".png", render(title, caption, headers, widths, visible)));
        }
        return images;
    }

    private static Font reportFont() {
        for (String family : List.of("Noto Sans CJK JP", "Yu Gothic", "Meiryo", Font.SANS_SERIF)) {
            var font = new Font(family, Font.PLAIN, 18);
            if (font.canDisplayUpTo("貸借対照表・月合計") == -1) {
                return font;
            }
        }
        return new Font(Font.SANS_SERIF, Font.PLAIN, 18);
    }

    private static int[] columnWidths(List<String> headers, List<List<String>> rows) {
        var probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics();
        try {
            FontMetrics metrics = probe.getFontMetrics(BODY);
            int[] widths = new int[headers.size()];
            for (int col = 0; col < widths.length; col++) {
                widths[col] = Math.max(col == 1 ? 176 : 108, metrics.stringWidth(headers.get(col)) + 30);
                for (var row : rows) {
                    widths[col] = Math.max(widths[col], metrics.stringWidth(row.get(col)) + 30);
                }
            }
            widths[1] += Math.max(0, 715 - Arrays.stream(widths).sum());
            return widths;
        } finally {
            probe.dispose();
        }
    }

    private static byte[] render(String title, String subtitle, List<String> headers, int[] widths,
                                 List<List<String>> rows) throws IOException {
        int width = Arrays.stream(widths).sum() + 2 * MARGIN;
        int tableWidth = width - 2 * MARGIN;
        int top = 105;
        var image = new BufferedImage(width, top + (rows.size() + 1) * ROW_HEIGHT + MARGIN, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setColor(INK);
            graphics.setFont(BODY.deriveFont(Font.BOLD, 30));
            graphics.drawString(title, MARGIN, 52);
            graphics.setFont(BODY);
            graphics.drawString(subtitle, MARGIN, 81);
            graphics.setColor(HEADER);
            graphics.fillRect(MARGIN, top, tableWidth, ROW_HEIGHT);
            graphics.setColor(Color.WHITE);
            drawRow(graphics, headers, widths, top);
            for (int index = 0; index < rows.size(); index++) {
                int y = top + (index + 1) * ROW_HEIGHT;
                graphics.setColor(index % 2 == 0 ? STRIPE : Color.WHITE);
                graphics.fillRect(MARGIN, y, tableWidth, ROW_HEIGHT);
                graphics.setColor(INK);
                drawRow(graphics, rows.get(index), widths, y);
            }
        } finally {
            graphics.dispose();
        }
        var output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) {
            throw new IOException("PNG encoder unavailable");
        }
        return output.toByteArray();
    }

    private static void drawRow(Graphics2D graphics, List<String> row, int[] widths, int top) {
        int x = MARGIN;
        for (int column = 0; column < widths.length; column++) {
            String text = row.get(column);
            int start = column >= 2
                    ? x + widths[column] - 15 - graphics.getFontMetrics().stringWidth(text)
                    : x + 15;
            graphics.drawString(text, start, top + 24);
            x += widths[column];
        }
    }

    record Image(String filename, byte[] png) {}
}
