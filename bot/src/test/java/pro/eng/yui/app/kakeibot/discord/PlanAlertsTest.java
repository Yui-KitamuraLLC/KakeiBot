package pro.eng.yui.app.kakeibot.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import net.dv8tion.jda.api.components.selections.SelectOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pro.eng.yui.app.kakeibot.data.local.PlanStore;
import pro.eng.yui.app.kakeibot.data.local.PlanStore.AlertSettings;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;
import pro.eng.yui.app.kakeibot.domain.model.Plan;
import pro.eng.yui.app.kakeibot.domain.model.Plan.Details;
import pro.eng.yui.app.kakeibot.domain.model.Plan.Type;
import pro.eng.yui.app.kakeibot.domain.model.PlanDate;

class PlanAlertsTest {
    @TempDir
    Path directory;

    @Test
    void planAddOnlyAsksForTheTypeBeforeOpeningTheMatchingForm() {
        var options = KakeiCommands.definition().getSubcommandGroups().getFirst().getSubcommands().stream()
                .filter(command -> command.getName().equals("add")).findFirst().orElseThrow().getOptions();
        assertEquals(1, options.size());
        assertEquals("type", options.getFirst().getName());
        assertTrue(options.getFirst().isRequired());
        assertEquals(List.of("in", "out"), options.getFirst().getChoices().stream()
                .map(choice -> choice.getAsString()).toList());

        var income = PlanInteractions.addForm(Type.IN, "book", MasterAccount.PRESETS);
        var payment = PlanInteractions.addForm(Type.OUT, "book", List.of());
        assertEquals(5, income.getComponents().size());
        assertEquals(4, payment.getComponents().size());
        assertEquals("static", income.getComponents().get(1).asLabel().getChild().asCheckbox().getCustomId());
        assertEquals("static", payment.getComponents().get(1).asLabel().getChild().asCheckbox().getCustomId());
        assertEquals(List.of("SALARY", "PENSION", "BENEFITS"),
                income.getComponents().get(2).asLabel().getChild().asStringSelectMenu().getOptions()
                        .stream().map(SelectOption::getValue).toList());
        assertEquals("title", payment.getComponents().get(2).asLabel().getChild().asTextInput().getCustomId());
        var paymentAmount = payment.getComponents().get(3).asLabel().getChild().asTextInput();
        assertEquals("amount", paymentAmount.getCustomId());
        assertFalse(paymentAmount.isRequired());
        assertTrue(income.getComponents().get(3).asLabel().getChild().asTextInput().isRequired());
        assertFalse(income.getId().equals(PlanInteractions.addForm(Type.IN, "other", MasterAccount.PRESETS).getId()));
    }

    @Test
    void paymentSummaryShowsAmountWhenSet() {
        var payment = new Plan("P-1", Type.OUT, new Details("2026-12-04", false, "電気代", "", "", 40_448, ""));
        var withoutAmount = plan("P-2", Type.OUT, "2026-12-04", false);

        assertEquals("P-1 ｜ 2026-12-04 ｜ 未払い ｜ 電気代 ｜ 40,448 円", PlanInteractions.describe(payment, payment.day()));
        assertEquals("P-2 ｜ 2026-12-04 ｜ 未払い ｜ 電気代", PlanInteractions.describe(withoutAmount, withoutAmount.day()));
    }

    @Test
    void weekendAdjustmentDependsOnPlanTypeAndCanBeDisabled() {
        for (String weekend : List.of("2026-12-19", "2026-12-20")) {
            assertEquals(LocalDate.parse("2026-12-18"), plan("1", Type.IN, weekend, false).day());
            assertEquals(LocalDate.parse("2026-12-21"), plan("2", Type.OUT, weekend, false).day());
            assertEquals(LocalDate.parse(weekend), plan("3", Type.IN, weekend, true).day());
            assertEquals(LocalDate.parse(weekend), plan("4", Type.OUT, weekend, true).day());
        }
        assertEquals(LocalDate.parse("2026-12-18"), plan("5", Type.OUT, "2026-12-18", false).day());
        assertEquals(LocalDate.parse("2027-01-01"), plan("6", Type.IN, "2027-01-02", false).day());
    }

    @Test
    void alertsUseTheAdjustedDayAndRespectJstStatusAndRestart() throws Exception {
        var store = new PlanStore(directory);
        assertFalse(store.snapshot().alerts().enabled());
        var settings = new AlertSettings(true, "101", "102", 1, "09:00");
        store.saveAlerts(settings);
        store.add(plan("weekend", Type.OUT, "2026-12-19", false));
        store.add(plan("paid", Type.OUT, "2026-12-19", false).setPaid(true));
        store.add(plan("salary", Type.IN, "2026-12-19", false));
        List<String> posted = new ArrayList<>();

        alertsAt(store, "2026-12-19T23:59:59Z", posted).check();
        assertTrue(posted.isEmpty());
        alertsAt(store, "2026-12-20T00:00:00Z", posted).check();
        assertEquals(List.of("101:102:weekend"), posted);
        var restarted = new PlanStore(directory);
        assertEquals(settings, restarted.snapshot().alerts());
        assertTrue(restarted.snapshot().plans().get("weekend").alerted());
        alertsAt(restarted, "2026-12-22T00:00:00Z", posted).check();
        assertEquals(1, posted.size());

        Plan edited = restarted.update("weekend", Type.OUT, null,
                plan -> plan.edit(details("2026-12-20", false)));
        assertTrue(edited.alerted());
        restarted.update("weekend", Type.OUT, edited.revision(), plan -> plan.edit(details("2026-12-23", false)));
        assertFalse(restarted.snapshot().plans().get("weekend").alerted());
        alertsAt(restarted, "2026-12-22T00:00:00Z", posted).check();
        assertEquals(List.of("101:102:weekend", "101:102:weekend"), posted);
    }

    @Test
    void failedPostingIsRetriedAndRemovalChecksTypeAndRevision() throws Exception {
        var store = new PlanStore(directory);
        store.saveAlerts(new AlertSettings(true, "101", "102", 0, "09:00"));
        var original = store.add(plan("payment", Type.OUT, "2026-12-19", true));
        var attempts = new AtomicInteger();
        var alerts = new PlanAlerts(store, clockAt("2026-12-19T00:00:00Z"), user -> true, (settings, plan) -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("Unavailable");
            }
        });
        alerts.check();
        assertFalse(store.snapshot().plans().get("payment").alerted());
        alerts.check();
        alerts.check();
        assertEquals(2, attempts.get());

        var edited = store.update("payment", Type.OUT, original.revision(), plan -> plan.setPaid(true));
        assertThrows(IllegalArgumentException.class,
                () -> store.update("payment", Type.OUT, original.revision(), plan -> null));
        assertThrows(IllegalArgumentException.class,
                () -> store.update("payment", Type.IN, edited.revision(), plan -> null));
        store.update("payment", Type.OUT, edited.revision(), plan -> null);
        assertTrue(store.snapshot().plans().isEmpty());
    }

    @Test
    void recurringPaymentAndAlertStateAreKeptPerDeadline() throws Exception {
        var store = new PlanStore(directory);
        store.saveAlerts(new AlertSettings(true, "101", "102", 0, "09:00"));
        LocalDate january = LocalDate.parse("2027-01-15");
        LocalDate february = LocalDate.parse("2027-02-15");
        LocalDate march = LocalDate.parse("2027-03-15");
        store.add(new Plan("recurring", Type.OUT, details("毎月15日", true), "2027-01-01")
                .setPaid(january, true));
        List<String> posted = new ArrayList<>();

        alertsAt(store, "2027-01-15T00:00:00Z", posted).check();
        assertTrue(posted.isEmpty());
        alertsAt(store, "2027-02-15T00:00:00Z", posted).check();
        var restarted = new PlanStore(directory);
        alertsAt(restarted, "2027-02-16T00:00:00Z", posted).check();
        assertEquals(1, posted.size());
        alertsAt(restarted, "2027-03-15T00:00:00Z", posted).check();
        assertEquals(2, posted.size());

        var plan = restarted.snapshot().plans().get("recurring");
        assertTrue(plan.paidOn(january));
        assertFalse(plan.paidOn(february));
        assertTrue(plan.alertedOn(february));
        assertTrue(plan.alertedOn(march));
    }

    @Test
    void recurringDaysHandleShortMonthsParityAndWeekendCarry() {
        var endOfMonth = new Plan("month-end", Type.OUT, details("月末", true), "2024-01-01");
        var even = new Plan("even", Type.OUT, details("偶数月31日", false), "2026-01-01");
        var odd = new Plan("odd", Type.IN, details("奇数月1日", false), "2026-01-01");
        assertEquals(LocalDate.parse("2024-02-29"), endOfMonth.nextDay(LocalDate.parse("2024-02-01")));
        assertEquals(LocalDate.parse("2025-02-28"), endOfMonth.nextDay(LocalDate.parse("2025-02-01")));
        assertEquals(LocalDate.parse("2026-03-02"), even.nextDay(LocalDate.parse("2026-03-01")));
        assertEquals(LocalDate.parse("2026-03-02"), even.latestDay(LocalDate.parse("2026-03-02")));
        assertEquals(LocalDate.parse("2027-04-30"), odd.nextDay(LocalDate.parse("2027-04-01")));
        assertEquals(LocalDate.parse("2027-04-30"), odd.latestDay(LocalDate.parse("2027-04-30")));
        assertThrows(IllegalArgumentException.class, () -> even.setPaid(LocalDate.parse("2026-02-28"), true));
    }

    @Test
    void annualDaysUseOnlyTheRequestedMonthAndHandleLeapYearsAndWeekendCarry() {
        var leapDay = new Plan("leap-day", Type.OUT, details("毎年2月29日", true), "2024-01-01");
        LocalDate first = LocalDate.parse("2024-02-29");
        LocalDate second = LocalDate.parse("2025-02-28");
        assertEquals(first, leapDay.nextDay(LocalDate.parse("2024-01-01")));
        assertEquals(second, leapDay.nextDay(first.plusDays(1)));
        assertEquals(first, leapDay.latestDay(second.minusDays(1)));
        assertFalse(leapDay.setPaid(first, true).paidOn(second));

        var monthEnd = new Plan("month-end", Type.OUT, details("毎年12月末", false), "2022-01-01");
        LocalDate adjusted = LocalDate.parse("2023-01-02");
        assertEquals(adjusted, monthEnd.nextDay(LocalDate.parse("2022-12-01")));
        assertEquals(adjusted, monthEnd.latestDay(adjusted));
        assertEquals(LocalDate.parse("2024-01-01"), monthEnd.nextDay(adjusted.plusDays(1)));

        for (String invalid : List.of("毎年0月末", "毎年13月1日", "毎年2月0日", "毎年2月32日")) {
            assertThrows(IllegalArgumentException.class, () -> PlanDate.parse(invalid));
        }
    }

    @Test
    void readsSingleDatesAndStateFromTheOldJsonFormat() throws Exception {
        Files.writeString(directory.resolve("plans.json"), """
                {"plans":{"P-old":{"id":"P-old","type":"OUT",
                  "details":{"date":"2026-12-19","fixedDate":false,"title":"電気代",
                    "category":"","categoryName":"","amount":0,"memo":""},
                  "paid":true,"alerted":true,"revision":"old-revision"}},
                  "alerts":{"enabled":true,"channelId":"101","userId":"102","daysBefore":0,"time":"09:00"}}
                """);
        var snapshot = new PlanStore(directory).snapshot();
        var plan = snapshot.plans().get("P-old");
        assertFalse(plan.recurring());
        assertEquals(LocalDate.parse("2026-12-21"), plan.day());
        assertTrue(plan.paid());
        assertTrue(plan.alerted());
        assertEquals("old-revision", plan.revision());
        assertEquals(new AlertSettings(true, "101", "102", 0, "09:00"), snapshot.alerts());
    }

    private static PlanAlerts alertsAt(PlanStore store, String instant, List<String> posted) {
        return new PlanAlerts(store, clockAt(instant), "102"::equals, (settings, plan) ->
                posted.add(settings.channelId() + ":" + settings.userId() + ":" + plan.plan().id()));
    }

    private static Clock clockAt(String instant) {
        return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    private static Plan plan(String id, Type type, String date, boolean fixedDate) {
        return new Plan(id, type, type == Type.OUT ? details(date, fixedDate)
                : new Details(date, fixedDate, "", "SALARY", "給料", 250_000, ""));
    }

    private static Details details(String date, boolean fixedDate) {
        return new Details(date, fixedDate, "電気代", "", "", 0, "");
    }
}
