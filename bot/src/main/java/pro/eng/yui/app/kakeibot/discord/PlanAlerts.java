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
    private final BiConsumer<AlertSettings, Plan> send;
    private final Map<String, LocalDate> sent = new HashMap<>();

    PlanAlerts(PlanStore store, Clock clock, Predicate<String> allowedUser, BiConsumer<AlertSettings, Plan> send) {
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
            channel.sendMessage("<@" + settings.userId() + "> 支払期限のお知らせ\n" + PlanInteractions.describe(plan))
                    .setAllowedMentions(List.of()).mentionUsers(settings.userId()).setSuppressEmbeds(true)
                    .timeout(20, TimeUnit.SECONDS).complete();
        });
        worker.scheduleWithFixedDelay(alerts::check, 0, 1, TimeUnit.MINUTES);
        return worker;
    }

    void check() {
        try {
            for (String id : new ArrayList<>(sent.keySet())) {
                store.markAlerted(id, sent.get(id));
                sent.remove(id);
            }
            var snapshot = store.snapshot();
            if (!snapshot.alerts().enabled() || !allowedUser.test(snapshot.alerts().userId())) {
                return;
            }
            for (Plan plan : snapshot.plans().values()) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                if (!due(plan, snapshot.alerts())) {
                    continue;
                }
                // Re-read before delivery so a change made while processing other plans takes effect.
                var latest = store.snapshot();
                var settings = latest.alerts();
                Plan current = latest.plans().get(plan.id());
                if (current != null && settings.enabled() && allowedUser.test(settings.userId())
                        && due(current, settings)) {
                    deliver(settings, current);
                }
            }
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Could not check or save payment alerts ({}).", failure.getClass().getSimpleName());
        }
    }

    private void deliver(AlertSettings settings, Plan plan) throws IOException {
        try {
            send.accept(settings, plan);
        } catch (RuntimeException failure) {
            LOG.warn("Could not send a payment alert ({}).", failure.getClass().getSimpleName());
            return;
        }
        sent.put(plan.id(), plan.day());
        store.markAlerted(plan.id(), plan.day());
        sent.remove(plan.id());
    }

    private boolean due(Plan plan, AlertSettings settings) {
        return plan.type() == Plan.Type.OUT && !plan.paid() && !plan.alerted()
                && !ZonedDateTime.now(clock.withZone(JST)).isBefore(plan.day()
                        .minusDays(settings.daysBefore()).atTime(settings.notificationTime()).atZone(JST));
    }
}
