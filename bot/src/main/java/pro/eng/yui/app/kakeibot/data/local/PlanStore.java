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
import pro.eng.yui.app.kakeibot.data.remote.PlanSheet;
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

    public record LinkedPlans(String spreadsheetId, Map<String, Plan> plans) {}

    private static final AlertSettings DEFAULT_ALERTS = new AlertSettings(false, "", "", 0, "09:00");
    private static final String MIGRATED = "complete";
    private final Gson gson = new Gson();
    private final Path directory;
    private final Path file;
    private final Path alertsFile;
    private final Path migrationFile;
    private final SpreadsheetConfig spreadsheet;
    private final PlanSheet sheet;

    public PlanStore(Path directory) {
        this(directory, null, null);
    }

    public PlanStore(Path directory, SpreadsheetConfig spreadsheet, PlanSheet sheet) {
        this.directory = directory;
        file = directory.resolve("plans.json");
        alertsFile = directory.resolve("plan-alerts.json");
        migrationFile = directory.resolve("plan-sheet-migration");
        this.spreadsheet = spreadsheet;
        this.sheet = sheet;
    }

    private Snapshot legacySnapshot() throws IOException {
        return read(file, Snapshot.class, new Snapshot(Map.of(), DEFAULT_ALERTS));
    }

    private <T> T read(Path path, Class<T> type, T fallback) throws IOException {
        try {
            return Objects.requireNonNull(gson.fromJson(Files.readString(path), type));
        } catch (NoSuchFileException missing) {
            return fallback;
        } catch (JsonParseException | NullPointerException invalid) {
            throw new IOException("Invalid saved plans.", invalid);
        }
    }

    public synchronized Snapshot snapshot() throws IOException, InterruptedException {
        return new Snapshot(linkedPlans().plans(), alertSettings());
    }

    public synchronized AlertSettings alertSettings() throws IOException {
        AlertSettings saved = read(alertsFile, AlertSettings.class, null);
        return saved == null ? legacySnapshot().alerts() : saved;
    }

    public synchronized LinkedPlans linkedPlans() throws IOException, InterruptedException {
        String id = spreadsheet == null ? "" : spreadsheet.currentId();
        return new LinkedPlans(id, open(id).plans());
    }

    public synchronized Plan add(String spreadsheetId, Plan plan) throws IOException, InterruptedException {
        var current = open(spreadsheetId);
        Plan existing = current.plans().get(plan.id());
        if (existing != null) {
            return existing;
        }
        current.save(plan.id(), plan);
        return plan;
    }

    public synchronized Plan add(Plan plan) throws IOException, InterruptedException {
        return add(spreadsheet == null ? "" : spreadsheet.currentId(), plan);
    }

    public synchronized Plan update(String id, Plan.Type type, String revision, UnaryOperator<Plan> change)
            throws IOException, InterruptedException {
        return update(spreadsheet == null ? "" : spreadsheet.currentId(), id, type, revision, change);
    }

    public synchronized Plan update(String spreadsheetId, String id, Plan.Type type, String revision,
                                    UnaryOperator<Plan> change) throws IOException, InterruptedException {
        var current = open(spreadsheetId);
        Plan plan = current.plans().get(id);
        if (plan == null || plan.type() != type) {
            throw new IllegalArgumentException("指定された予定が見つかりません。種別と予定IDを確認してください。");
        }
        if (revision != null && !plan.revision().equals(revision)) {
            throw new IllegalArgumentException("予定が変更されています。コマンドを実行し直してください。");
        }
        Plan updated = change.apply(plan);
        if (updated != plan) {
            current.save(id, updated);
        }
        return updated;
    }

    public synchronized void markAlerted(String spreadsheetId, String id, LocalDate date)
            throws IOException, InterruptedException {
        if (spreadsheet != null && !spreadsheetId.equals(spreadsheet.currentId())) {
            return;
        }
        var current = open(spreadsheetId);
        Plan plan = current.plans().get(id);
        if (plan != null && plan.occursOn(date) && !plan.alertedOn(date)) {
            current.save(id, plan.markAlerted(date));
        }
    }

    public synchronized void saveAlerts(AlertSettings settings) throws IOException {
        save(alertsFile, gson.toJson(settings));
    }

    private State open(String id) throws IOException, InterruptedException {
        if (sheet != null) {
            if (id.isEmpty()) {
                throw new IllegalArgumentException("先にスプレッドシートの連携先を設定してください。");
            }
            if (!id.equals(spreadsheet.currentId())) {
                throw new IllegalArgumentException("スプレッドシートの連携先が変更されました。コマンドを実行し直してください。");
            }
            var session = sheet.open(id, () -> plansToMigrate(id));
            if (id.equals(read(migrationFile, String.class, ""))) {
                if (!Files.exists(alertsFile)) {
                    saveAlerts(legacySnapshot().alerts());
                }
                save(migrationFile, gson.toJson(MIGRATED));
            }
            return new State(session.plans(), session::save);
        }
        Snapshot local = legacySnapshot();
        return new State(local.plans(), (planId, plan) -> {
            Map<String, Plan> plans = new LinkedHashMap<>(local.plans());
            if (plan == null) {
                plans.remove(planId);
            } else {
                plans.put(planId, plan);
            }
            save(file, gson.toJson(new Snapshot(plans, local.alerts())));
        });
    }

    private Map<String, Plan> plansToMigrate(String id) throws IOException {
        String target = read(migrationFile, String.class, "");
        if (!target.isEmpty() && !target.equals(id)) {
            return Map.of();
        }
        var plans = legacySnapshot().plans();
        if (!plans.isEmpty() && target.isEmpty()) {
            save(migrationFile, gson.toJson(id));
        }
        return plans;
    }

    private void save(Path destination, String content) throws IOException {
        Files.createDirectories(directory);
        Path pending = Files.createTempFile(directory, "plans-", ".tmp");
        try {
            Files.writeString(pending, content);
            Files.move(pending, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private record State(Map<String, Plan> plans, Save savePlan) {
        void save(String id, Plan plan) throws IOException, InterruptedException {
            savePlan.apply(id, plan);
        }
    }

    @FunctionalInterface
    private interface Save {
        void apply(String id, Plan plan) throws IOException, InterruptedException;
    }
}
