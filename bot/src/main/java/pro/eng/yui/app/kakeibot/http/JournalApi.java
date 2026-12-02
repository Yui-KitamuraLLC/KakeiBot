package pro.eng.yui.app.kakeibot.http;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;

import com.google.auth.oauth2.TokenVerifier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import pro.eng.yui.app.kakeibot.data.local.SpreadsheetConfig;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore.Correction;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore.CorrectionTarget;
import pro.eng.yui.app.kakeibot.domain.model.JournalEntry;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Type;
import pro.eng.yui.app.kakeibot.domain.model.SpreadsheetId;

public final class JournalApi implements AutoCloseable {
    static final String PATH = "/product/kkbot/v1/api";
    private static final String PORT_ENV = "KAKEIBOT_SHEETS_API_PORT";
    private static final String AUDIENCE_ENV = "KAKEIBOT_SHEETS_API_AUDIENCE";
    private static final String USERS_ENV = "KAKEIBOT_SHEETS_API_GOOGLE_SUBJECTS";
    private static final int MAX_BODY_BYTES = 32 * 1024;
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final Set<String> FIELDS = Set.of("spreadsheetId", "operationId", "type", "date", "amount",
            "category", "from", "to", "counterparty", "memo");

    private static final Set<String> CHANGE_FIELDS = Set.of("spreadsheetId", "action", "transactionId",
            "operationId", "snapshot", "amount", "category", "from", "to", "memo");

    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore requests = new Semaphore(8);
    private final SpreadsheetConfig config;
    private final Authenticate authenticate;
    private final Register register;
    private final Changes changes;
    private final Set<String> allowedSubjects;

    public static JournalApi startFromEnvironment(SpreadsheetConfig config, JournalStore store) throws IOException {
        String configuredPort = System.getenv(PORT_ENV);
        if (configuredPort == null || configuredPort.isBlank()) {
            return null;
        }
        int port;
        try {
            port = Integer.parseInt(configuredPort.strip());
            if (port < 1 || port > 65535) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(PORT_ENV + " must contain a TCP port.");
        }
        String audience = System.getenv().getOrDefault(AUDIENCE_ENV, "").strip();
        Set<String> subjects = Arrays.stream(System.getenv().getOrDefault(USERS_ENV, "").split(","))
                .map(String::strip).collect(Collectors.toUnmodifiableSet());
        if (audience.isEmpty() || subjects.stream().anyMatch(subject -> !subject.matches("[0-9]{1,32}"))
                || subjects.isEmpty()) {
            throw new IllegalArgumentException(AUDIENCE_ENV + " and " + USERS_ENV + " must be configured.");
        }
        TokenVerifier verifier = TokenVerifier.newBuilder().setAudience(audience)
                .setIssuer("https://accounts.google.com").build();
        return new JournalApi(port, config, token -> {
            try {
                return verifier.verify(token).getPayload().getSubject();
            } catch (TokenVerifier.VerificationException | RuntimeException invalid) {
                return null;
            }
        }, subjects, store::register, new Changes(store::inspect, store::amend));
    }

    JournalApi(int port, SpreadsheetConfig config, Authenticate authenticate, Set<String> allowedSubjects,
               Register register) throws IOException {
        this(port, config, authenticate, allowedSubjects, register, null);
    }

    JournalApi(int port, SpreadsheetConfig config, Authenticate authenticate, Set<String> allowedSubjects,
               Register register, Changes changes) throws IOException {
        this.changes = changes;
        this.config = config;
        this.authenticate = authenticate;
        this.allowedSubjects = allowedSubjects;
        this.register = register;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
        server.createContext(PATH, this::handle);
        server.setExecutor(executor);
        server.start();
    }

    int port() {
        return server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!PATH.equals(exchange.getRequestURI().getRawPath())) {
                error(exchange, 404, "not_found", "指定された API がありません。");
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                error(exchange, 405, "method_not_allowed", "POST で送信してください。");
                return;
            }
            if (!requests.tryAcquire()) {
                error(exchange, 503, "busy", "同じ操作IDで時間をおいて再試行してください。");
                return;
            }
            try {
                submit(exchange);
            } finally {
                requests.release();
            }
        }
    }

    private void submit(HttpExchange exchange) throws IOException {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        String subject = authorization != null && authorization.length() <= 8192
                && authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                ? authenticate.subject(authorization.substring(7)) : null;
        if (subject == null) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            error(exchange, 401, "unauthenticated", "Google アカウントの認証が必要です。");
            return;
        }
        if (!allowedSubjects.contains(subject)) {
            error(exchange, 403, "forbidden", "この Google アカウントには仕訳を操作する権限がありません。");
            return;
        }
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            error(exchange, 415, "unsupported_media_type", "application/json で送信してください。");
            return;
        }
        byte[] raw = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (raw.length > MAX_BODY_BYTES) {
            error(exchange, 413, "payload_too_large", "入力データが大きすぎます。");
            return;
        }
        try {
            JsonObject json = JSON.fromJson(new String(raw, StandardCharsets.UTF_8), JsonObject.class);
            if (json == null) {
                throw new IllegalArgumentException("JSON の入力項目を確認してください。");
            }
            String spreadsheetId = text(json, "spreadsheetId");
            if (!SpreadsheetId.isValid(spreadsheetId)) {
                throw new IllegalArgumentException("spreadsheetId を確認してください。");
            }
            if (!spreadsheetId.equals(config.currentId())) {
                error(exchange, 409, "spreadsheet_mismatch", "Bot に設定した連携先のスプレッドシートを確認してください。");
                return;
            }
            JsonObject result = json.has("action")
                    ? change(spreadsheetId, subject, json)
                    : entryJson(register.apply(spreadsheetId, subject, parse(json), "スプレッドシート"));
            reply(exchange, 200, result);
        } catch (JsonParseException failure) {
            error(exchange, 400, "invalid_input", "JSON の入力形式を確認してください。");
        } catch (JournalStore.TransactionMissing failure) {
            error(exchange, 404, "transaction_missing", "該当する取引IDがありません。");
        } catch (JournalStore.TransactionChanged failure) {
            error(exchange, 409, "transaction_changed", "仕訳の内容が変わりました。再度対象を表示してください。");
        } catch (JournalStore.OperationConflict failure) {
            error(exchange, 409, "operation_conflict", "この操作IDは別の内容で登録済みか、取引が取り消されています。");
        } catch (JournalStore.ReportConflict failure) {
            error(exchange, 409, "report_conflict", failure.getMessage());
        } catch (IllegalArgumentException failure) {
            error(exchange, 400, "invalid_input", failure.getMessage());
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            error(exchange, 503, "unavailable", "同じ操作IDで再試行してください。");
        } catch (IOException | RuntimeException failure) {
            error(exchange, 503, "unavailable", "仕訳を確認できませんでした。同じ操作IDで再試行してください。");
        }
    }

    private JsonObject change(String spreadsheetId, String subject, JsonObject json)
            throws IOException, InterruptedException {
        if (changes == null || !CHANGE_FIELDS.containsAll(json.keySet())) {
            throw new IllegalArgumentException("修正の入力項目を確認してください。");
        }
        String action = text(json, "action");
        String id = text(json, "transactionId");
        if ("inspect".equals(action)) {
            if (!Set.of("spreadsheetId", "action", "transactionId").containsAll(json.keySet())) {
                throw new IllegalArgumentException("照会には取引IDを指定してください。");
            }
            CorrectionTarget target = changes.inspect().apply(spreadsheetId, id);
            JsonObject result = entryJson(target.entry());
            result.addProperty("snapshot", target.snapshot());
            result.addProperty("type", target.type().name().toLowerCase(Locale.ROOT));
            result.addProperty("category", target.category());
            result.addProperty("from", target.from());
            result.addProperty("to", target.to());
            return result;
        }
        String snapshot = text(json, "snapshot");
        if (!snapshot.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("対象を表示してから確定してください。");
        }
        Correction correction = switch (action) {
            case "cancel" -> {
                if (!Set.of("spreadsheetId", "action", "transactionId", "operationId", "snapshot")
                        .containsAll(json.keySet())) {
                    throw new IllegalArgumentException("取消には訂正後の入力欄を空にしてください。");
                }
                yield null;
            }
            case "correct" -> new Correction(json.has("amount") ? amount(json) : null, text(json, "category"),
                    text(json, "from"), text(json, "to"), json.has("memo") ? text(json, "memo") : null);
            default -> throw new IllegalArgumentException("操作に照会、訂正、または取消を指定してください。");
        };
        String changed = changes.amend().apply(spreadsheetId, subject, operationId(json), id, snapshot, correction);
        JsonObject result = new JsonObject();
        result.addProperty("transactionId", changed);
        result.addProperty("action", action);
        return result;
    }

    private static JsonObject entryJson(JournalEntry entry) {
        JsonObject result = new JsonObject();
        result.addProperty("transactionId", entry.id());
        result.addProperty("date", entry.date().toString());
        result.addProperty("debit", entry.debit());
        result.addProperty("credit", entry.credit());
        result.addProperty("amount", entry.amount());
        result.addProperty("memo", entry.memo());
        result.addProperty("source", entry.source());
        return result;
    }

    private static JournalSubmission parse(JsonObject json) {
        if (!FIELDS.containsAll(json.keySet())) {
            throw new IllegalArgumentException("JSON の入力項目を確認してください。");
        }
        Type type = switch (text(json, "type").toLowerCase(Locale.ROOT)) {
            case "out" -> Type.OUT;
            case "in" -> Type.IN;
            case "move" -> Type.MOVE;
            default -> throw new IllegalArgumentException("type は out、in、move のいずれかを指定してください。");
        };
        String dateText = text(json, "date");
        LocalDate date = null;
        if (!dateText.isEmpty()) {
            try {
                date = LocalDate.parse(dateText);
            } catch (DateTimeParseException failure) {
                throw new IllegalArgumentException("取引日は YYYY-MM-DD 形式で指定してください。");
            }
        }
        return new JournalSubmission(operationId(json), type, date, amount(json), text(json, "category"),
                text(json, "from"), text(json, "to"), text(json, "counterparty"), text(json, "memo"));
    }

    private static UUID operationId(JsonObject json) {
        String operation = text(json, "operationId");
        if (!operation.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("operationId は UUID で指定してください。");
        }
        return UUID.fromString(operation);
    }

    private static long amount(JsonObject json) {
        JsonElement amount = json.get("amount");
        if (amount == null || !amount.isJsonPrimitive() || !amount.getAsJsonPrimitive().isNumber()
                || !amount.getAsString().matches("[1-9][0-9]{0,14}")) {
            throw new IllegalArgumentException("金額は1円以上15桁以内の整数で指定してください。");
        }
        return amount.getAsLong();
    }

    private static String text(JsonObject json, String key) {
        JsonElement value = json.get(key);
        if (value == null) {
            return "";
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " は文字列で指定してください。");
        }
        return value.getAsString().strip();
    }

    private static void error(HttpExchange exchange, int status, String code, String message) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("error", code);
        body.addProperty("message", message);
        reply(exchange, status, body);
    }

    private static void reply(HttpExchange exchange, int status, JsonObject body) throws IOException {
        byte[] bytes = JSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    record Changes(Inspect inspect, Amend amend) {}

    @FunctionalInterface
    interface Inspect {
        CorrectionTarget apply(String spreadsheetId, String transactionId) throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface Amend {
        String apply(String spreadsheetId, String principal, UUID operationId, String transactionId, String snapshot,
                     Correction correction) throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface Authenticate {
        String subject(String token);
    }

    @FunctionalInterface
    interface Register {
        JournalEntry apply(String spreadsheetId, String principal, JournalSubmission submission, String source)
                throws IOException, InterruptedException;
    }
}
