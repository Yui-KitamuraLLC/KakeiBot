package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

import net.dv8tion.jda.api.JDA;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pro.eng.yui.app.kakeibot.data.local.PlanStore;
import pro.eng.yui.app.kakeibot.data.local.PlanStore.AlertSettings;
import pro.eng.yui.app.kakeibot.domain.model.Plan;

public final class PlanAlerts {
    static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final Logger LOG = LoggerFactory.getLogger(PlanAlerts.class);

    private final PlanStore store;
    private final Clock clock;
    private final Predicate<String> allowedUser;
    private final BiConsumer<AlertSettings, Occurrence> send;
    private final Map<Delivery, LocalDate> sent = new HashMap<>();

    PlanAlerts(PlanStore store, Clock clock, Predicate<String> allowedUser, BiConsumer<AlertSettings, Occurrence> send) {
        this.store = store;
        this.clock = clock;
        this.allowedUser = allowedUser;
        this.send = send;
    }

    public static ScheduledExecutorService start(JDA bot, PlanStore store, Predicate<String> allowedUser) {
        var worker = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("kakeibot-plan-alerts").factory());
        var alerts = new PlanAlerts(store, Clock.system(JST), allowedUser, (settings, plan) -> {
            var channel = bot.getTextChannelById(settings.channelId());
            if (channel == null || !channel.canTalk()) {
                throw new IllegalStateException("Alert channel is unavailable.");
            }
            channel.sendMessage("<@" + settings.userId() + "> 支払期限のお知らせ\n"
                            + PlanInteractions.describe(plan.plan(), plan.date()))
                    .setAllowedMentions(List.of()).mentionUsers(settings.userId()).setSuppressEmbeds(true)
                    .timeout(20, TimeUnit.SECONDS).complete();
        });
        worker.scheduleWithFixedDelay(alerts::check, 0, 1, TimeUnit.MINUTES);
        return worker;
    }

    void check() {
        try {
            for (Delivery delivery : new ArrayList<>(sent.keySet())) {
                store.markAlerted(delivery.spreadsheetId(), delivery.planId(), sent.get(delivery));
                sent.remove(delivery);
            }
            var initialSettings = store.alertSettings();
            if (!initialSettings.enabled() || !allowedUser.test(initialSettings.userId())) {
                return;
            }
            var snapshot = store.linkedPlans();
            for (Plan plan : snapshot.plans().values()) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                if (dueDate(plan, initialSettings) == null) {
                    continue;
                }
                // Re-read before delivery so a change made while processing other plans takes effect.
                var settings = store.alertSettings();
                var latest = store.linkedPlans();
                if (!snapshot.spreadsheetId().equals(latest.spreadsheetId())) {
                    return;
                }
                Plan current = latest.plans().get(plan.id());
                if (current != null && settings.enabled() && allowedUser.test(settings.userId())) {
                    LocalDate date = dueDate(current, settings);
                    if (date != null) {
                        deliver(settings, new Delivery(latest.spreadsheetId(), current.id()), new Occurrence(current, date));
                    }
                }
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Could not check or save payment alerts ({}).", failure.getClass().getSimpleName());
        }
    }

    private void deliver(AlertSettings settings, Delivery delivery, Occurrence occurrence)
            throws IOException, InterruptedException {
        try {
            send.accept(settings, occurrence);
        } catch (RuntimeException failure) {
            LOG.warn("Could not send a payment alert ({}).", failure.getClass().getSimpleName());
            return;
        }
        sent.put(delivery, occurrence.date());
        store.markAlerted(delivery.spreadsheetId(), delivery.planId(), occurrence.date());
        sent.remove(delivery);
    }

    private LocalDate dueDate(Plan plan, AlertSettings settings) {
        if (plan.type() != Plan.Type.OUT) {
            return null;
        }
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(JST));
        LocalDate cutoff = now.toLocalDate().plusDays(settings.daysBefore());
        if (now.toLocalTime().isBefore(settings.notificationTime())) {
            cutoff = cutoff.minusDays(1);
        }
        LocalDate date = plan.latestDay(cutoff);
        return date == null || date.isAfter(cutoff) || plan.paidOn(date) || plan.alertedOn(date) ? null : date;
    }

    record Occurrence(Plan plan, LocalDate date) {}

    private record Delivery(String spreadsheetId, String planId) {}
}
