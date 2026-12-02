package pro.eng.yui.app.kakeibot.data.local;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalTime;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import pro.eng.yui.app.kakeibot.domain.model.Plan;

public final class PlanStore {
    public record AlertSettings(boolean enabled, String channelId, String userId, int daysBefore, String time) {
        public LocalTime notificationTime() {
            return LocalTime.parse(time);
        }
    }

    public record Snapshot(Map<String, Plan> plans, AlertSettings alerts) {
        public Snapshot {
            plans = Map.copyOf(plans);
            Objects.requireNonNull(alerts);
        }
    }

    private final Gson gson = new Gson();
    private final Path directory;
    private final Path file;

    public PlanStore(Path directory) {
        this.directory = directory;
        file = directory.resolve("plans.json");
    }

    public synchronized Snapshot snapshot() throws IOException {
        try {
            return Objects.requireNonNull(gson.fromJson(Files.readString(file), Snapshot.class));
        } catch (NoSuchFileException missing) {
            return new Snapshot(Map.of(), new AlertSettings(false, "", "", 0, "09:00"));
        } catch (JsonParseException | NullPointerException invalid) {
            throw new IOException("Invalid saved plans.", invalid);
        }
    }

    public synchronized Plan add(Plan plan) throws IOException {
        Snapshot current = snapshot();
        Plan existing = current.plans().get(plan.id());
        if (existing != null) {
            return existing;
        }
        savePlan(current, plan.id(), plan);
        return plan;
    }

    public synchronized Plan update(String id, Plan.Type type, String revision, UnaryOperator<Plan> change)
            throws IOException {
        Snapshot current = snapshot();
        Plan plan = current.plans().get(id);
        if (plan == null || plan.type() != type) {
            throw new IllegalArgumentException("指定された予定が見つかりません。種別と予定IDを確認してください。");
        }
        if (revision != null && !plan.revision().equals(revision)) {
            throw new IllegalArgumentException("予定が変更されています。コマンドを実行し直してください。");
        }
        Plan updated = change.apply(plan);
        if (updated != plan) {
            savePlan(current, id, updated);
        }
        return updated;
    }

    public synchronized void markAlerted(String id, LocalDate date) throws IOException {
        Snapshot current = snapshot();
        Plan plan = current.plans().get(id);
        if (plan != null && !plan.alerted() && plan.day().equals(date)) {
            savePlan(current, id, plan.markAlerted());
        }
    }

    public synchronized void saveAlerts(AlertSettings settings) throws IOException {
        save(new Snapshot(snapshot().plans(), settings));
    }

    private void savePlan(Snapshot current, String id, Plan plan) throws IOException {
        Map<String, Plan> plans = new LinkedHashMap<>(current.plans());
        if (plan == null) {
            plans.remove(id);
        } else {
            plans.put(id, plan);
        }
        save(new Snapshot(plans, current.alerts()));
    }

    private void save(Snapshot state) throws IOException {
        Files.createDirectories(directory);
        Path pending = Files.createTempFile(directory, "plans-", ".tmp");
        try {
            Files.writeString(pending, gson.toJson(state));
            Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }
}
