package pro.eng.yui.app.kakeibot.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pro.eng.yui.app.kakeibot.data.local.PlanStore;
import pro.eng.yui.app.kakeibot.data.local.PlanStore.AlertSettings;
import pro.eng.yui.app.kakeibot.domain.model.Plan;
import pro.eng.yui.app.kakeibot.domain.model.Plan.Details;
import pro.eng.yui.app.kakeibot.domain.model.Plan.Type;

class PlanAlertsTest {
    @TempDir
    Path directory;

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

    private static PlanAlerts alertsAt(PlanStore store, String instant, List<String> posted) {
        return new PlanAlerts(store, clockAt(instant), "102"::equals, (settings, plan) ->
                posted.add(settings.channelId() + ":" + settings.userId() + ":" + plan.id()));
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
