package pro.eng.yui.app.kakeibot.discord;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import pro.eng.yui.app.kakeibot.domain.model.JournalEntry;
import pro.eng.yui.app.kakeibot.domain.model.JournalReport;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;
import pro.eng.yui.app.kakeibot.domain.model.Plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification.EXPENSE;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification.REVENUE;

final class ViewReportTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);
    private static final JournalInteractions.Period PERIOD = new JournalInteractions.Period(
            LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

    @Test
    void reportsUseEffectiveEntriesAndSeparateTodayFromPeriodEnd() {
        var accounts = List.of(MasterAccount.CASH,
                new MasterAccount("BANK", "普通預金", MasterAccount.Kind.DEPOSIT, false),
                new MasterAccount("CARD", "カード", MasterAccount.Kind.CARD, true),
                new MasterAccount("FOOD", "食費", MasterAccount.Kind.EXPENSE, true),
                new MasterAccount("INCOME", "給料", MasterAccount.Kind.INCOME, true));
        var entries = List.of(
                entry("INI-26110001", "2026-11-01", "CASH", "OPENING", 1000),
                entry("INI-26110002", "2026-11-01", "OPENING", "CARD", 500),
                entry("TRN-26110001", "2026-11-01", "FOOD", "CARD", 90),
                entry("FIX-26110001", "2026-12-01", "FOOD", "CARD", 25),
                entry("TRN-26110002", "2026-11-30", "BANK", "INCOME", 100),
                entry("TRN-26110003", "2026-11-30", "BANK", "CASH", 50),
                entry("TRN-26120001", "2026-12-02", "CARD", "BANK", 60),
                entry("TRN-26120002", "2026-12-03", "BANK", "INCOME", 900))
                .stream().collect(Collectors.toMap(JournalEntry::id, Function.identity()));

        var report = JournalReport.summarize(entries, accounts, PERIOD.start(), PERIOD.end(), TODAY);

        var month = report.months().getFirst();
        assertEquals(YearMonth.of(2026, 11), month.month());
        assertEquals(BigInteger.valueOf(25), month.total(EXPENSE));
        assertEquals(BigInteger.valueOf(100), month.total(REVENUE));
        assertEquals(List.of(950L, 150L, 525L), report.balances().stream().map(b -> b.amount().longValueExact()).toList());
        assertEquals(List.of(-50L, 150L, 25L), report.balances().stream().map(b -> b.change().longValueExact()).toList());
        assertEquals(BigInteger.valueOf(1040), report.cashToday());
    }

    @Test
    void scheduleShowsAdjustedDatesAndMarksUnknownPayments() {
        var plans = List.of(
                plan("past", Plan.Type.IN, "2026-12-01", 900),
                plan("weekend", Plan.Type.IN, "2026-12-05", 200),
                plan("paid", Plan.Type.OUT, "2026-12-05", 300).setPaid(true),
                plan("unpaid", Plan.Type.OUT, "2026-12-09", 0),
                plan("last", Plan.Type.IN, "2027-01-02", 100, true),
                plan("later", Plan.Type.IN, "2027-01-03", 900, true));
        String message = ViewSchedule.messages(TODAY, BigInteger.valueOf(1000), plans).getFirst();
        assertTrue(message.contains("2026-12-04（入力日 2026-12-05）"));
        assertTrue(message.contains("2026-12-07 の現預金見込み  1,200 円"));
        assertTrue(message.contains("2026-12-09 の現預金見込み  算出不可"));
        assertTrue(message.contains("2027-01-02 の現預金見込み  算出不可"));
        assertFalse(message.contains("past"));
        assertFalse(message.contains("later"));
    }

    @Test
    void scheduleSubtractsRegisteredPaymentsAndAddsRecurringIncome() {
        var payment = new Plan("payment", Plan.Type.OUT,
                new Plan.Details("2026-12-04", false, "クレカ引落し", "", "", 40_448, ""));
        var pension = new Plan("pension", Plan.Type.IN,
                new Plan.Details("偶数月15日", false, "", "PENSION", "年金", 152_456, ""), TODAY.toString());

        String message = ViewSchedule.messages(TODAY, BigInteger.valueOf(100_000), List.of(payment, pension))
                .getFirst();

        assertTrue(message.contains("2026-12-04 の現預金見込み  59,552 円"));
        assertTrue(message.contains("2026-12-15 の現預金見込み  212,008 円"));
    }

    @Test
    void scheduleShowsAllRecurringOccurrencesAndTheirOwnPaymentStatuses() {
        var monthly = new Plan("monthly", Plan.Type.OUT,
                new Plan.Details("毎月2日", true, "家賃", "", "", 0, ""), TODAY.toString()).setPaid(TODAY, true);
        String message = ViewSchedule.messages(TODAY, BigInteger.valueOf(1000), List.of(monthly)).getFirst();

        assertTrue(message.contains("2026-12-02（毎月2日） ｜ 支払済み"));
        assertTrue(message.contains("2026-12-02 の現預金見込み  1,000 円"));
        assertTrue(message.contains("2027-01-02（毎月2日） ｜ 未払い"));
        assertTrue(message.contains("2027-01-02 の現預金見込み  算出不可"));
    }

    @Test
    void emptyAndPagedReportsProduceReadablePngFiles() throws Exception {
        var balances = IntStream.range(0, 30).mapToObj(index -> new JournalReport.Balance(
                new MasterAccount("BANK" + index, "長い口座名".repeat(12) + index, MasterAccount.Kind.DEPOSIT, true),
                BigInteger.valueOf(index), BigInteger.ZERO)).toList();
        var report = new JournalReport(List.of(), balances, BigInteger.ZERO);

        var trend = ViewReportImages.trend(report, PERIOD);
        var balance = ViewReportImages.balance(report, PERIOD);
        assertEquals(List.of("spending-trend.png"), trend.stream().map(ViewReportImages.Image::filename).toList());
        assertEquals(List.of("balance-sheet-1.png", "balance-sheet-2.png"),
                balance.stream().map(ViewReportImages.Image::filename).toList());
        for (var image : List.of(trend.getFirst(), balance.getFirst(), balance.getLast())) {
            var png = ImageIO.read(new ByteArrayInputStream(image.png()));
            assertTrue(png.getWidth() > 700);
            assertTrue(png.getHeight() > 150);
        }
    }

    private static JournalEntry entry(String id, String date, String debit, String credit, long amount) {
        return new JournalEntry(id, LocalDate.parse(date), debit, credit, amount, "", "Discord");
    }

    private static Plan plan(String id, Plan.Type type, String date, long amount) {
        return plan(id, type, date, amount, false);
    }

    private static Plan plan(String id, Plan.Type type, String date, long amount, boolean fixed) {
        return new Plan(id, type, new Plan.Details(date, fixed, id, "", id, amount, ""));
    }
}
