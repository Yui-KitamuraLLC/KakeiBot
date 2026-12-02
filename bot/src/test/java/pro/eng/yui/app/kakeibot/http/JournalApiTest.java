package pro.eng.yui.app.kakeibot.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pro.eng.yui.app.kakeibot.data.local.SpreadsheetConfig;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore;
import pro.eng.yui.app.kakeibot.domain.model.JournalEntry;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Type;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;

final class JournalApiTest {
    private static final String SPREADSHEET_ID = "TestSheetABCDEFGHIJKLMNOPQRSTUVWXYZ012345";
    private static final String PAYLOAD = """
            {"spreadsheetId":"%s","operationId":"9264e158-1d6b-4a12-bd47-9f82ad82e401",
             "type":"out","amount":1200,"category":"FOOD","from":"CASH","memo":"昼食"}
            """.formatted(SPREADSHEET_ID);
    @TempDir
    Path directory;

    @Test
    void authenticatesAndRegistersOnlyForTheLinkedSpreadsheet() throws Exception {
        SpreadsheetConfig config = new SpreadsheetConfig(directory);
        config.save(SPREADSHEET_ID);
        AtomicInteger calls = new AtomicInteger();
        try (JournalApi api = new JournalApi(0, config, token -> token, Set.of("allowed"),
                (id, principal, request, source) -> {
                    assertEquals(SPREADSHEET_ID, id);
                    assertEquals("allowed", principal);
                    calls.incrementAndGet();
                    return request.entry("TRN-26120001", LocalDate.of(2026, 12, 2), MasterAccount.PRESETS, source);
                })) {
            assertEquals(405, send(api, "GET", null, "").statusCode());
            assertEquals(401, send(api, "POST", null, PAYLOAD).statusCode());
            assertEquals(403, send(api, "POST", "other", PAYLOAD).statusCode());
            assertEquals(400, send(api, "POST", "allowed", PAYLOAD.replace("1200", "1.2")).statusCode());
            assertEquals(400, send(api, "POST", "allowed", PAYLOAD.replace("\"out\"", "\"opening\"")).statusCode());
            assertEquals(409, send(api, "POST", "allowed", PAYLOAD.replace("TestSheet", "WrongSheet")).statusCode());
            assertEquals(0, calls.get());

            var result = send(api, "POST", "allowed", PAYLOAD);
            assertEquals(200, result.statusCode());
            assertTrue(result.body().contains("\"transactionId\":\"TRN-26120001\""));
            assertTrue(result.body().contains("\"debit\":\"FOOD\""));
            assertTrue(result.body().contains("\"credit\":\"CASH\""));
            assertTrue(result.body().contains("昼食"));
            assertEquals(1, calls.get());
        }
    }

    @Test
    void distinguishesOperationConflictFromRetryableFailure() throws Exception {
        SpreadsheetConfig config = new SpreadsheetConfig(directory);
        config.save(SPREADSHEET_ID);
        try (JournalApi api = new JournalApi(0, config, token -> token, Set.of("allowed"),
                (id, principal, request, source) -> {
                    if (request.amount() == 1200) {
                        throw new JournalStore.OperationConflict();
                    }
                    throw new IOException("internal detail");
                })) {
            var conflict = send(api, "POST", "allowed", PAYLOAD);
            assertEquals(409, conflict.statusCode());
            assertTrue(conflict.body().contains("operation_conflict"));
            var failed = send(api, "POST", "allowed", PAYLOAD.replace("1200", "1500"));
            assertEquals(503, failed.statusCode());
            assertTrue(failed.body().contains("同じ操作ID"));
        }
    }

    @Test
    void sheetCorrectionPreviewsAndAmendsThroughTheAuthenticatedEndpoint() throws Exception {
        SpreadsheetConfig config = new SpreadsheetConfig(directory);
        config.save(SPREADSHEET_ID);
        String snapshot = "a".repeat(64);
        String preview = """
                {"spreadsheetId":"%s","action":"inspect","transactionId":"TRN-26120001"}
                """.formatted(SPREADSHEET_ID);
        String commit = """
                {"spreadsheetId":"%s","action":"correct","transactionId":"TRN-26120001",
                 "snapshot":"%s","operationId":"9264e158-1d6b-4a12-bd47-9f82ad82e401","amount":700,"memo":""}
                """.formatted(SPREADSHEET_ID, snapshot);
        var entry = new JournalEntry("TRN-26120001", LocalDate.of(2026, 12, 2), "FOOD", "CASH", 1200, "昼食", "Discord");
        var inspections = new AtomicInteger();
        var writes = new AtomicInteger();
        var changes = new JournalApi.Changes((book, id) -> {
            assertEquals(SPREADSHEET_ID, book);
            if (!entry.id().equals(id)) {
                throw new JournalStore.TransactionMissing();
            }
            inspections.incrementAndGet();
            return new JournalStore.CorrectionTarget(entry, snapshot, Type.OUT, "FOOD", "CASH", "");
        }, (book, user, operation, id, expected, correction) -> {
            assertEquals("allowed", user);
            if (!snapshot.equals(expected)) {
                throw new JournalStore.TransactionChanged();
            }
            assertEquals(Long.valueOf(700), correction.amount());
            assertEquals("", correction.memo());
            writes.incrementAndGet();
            return id;
        });
        try (JournalApi api = new JournalApi(0, config, token -> token, Set.of("allowed"),
                (id, principal, request, source) -> { throw new AssertionError("unexpected registration"); }, changes)) {
            assertEquals(403, send(api, "POST", "other", preview).statusCode());
            assertEquals(404, send(api, "POST", "allowed", preview.replace("26120001", "26120002")).statusCode());
            var shown = send(api, "POST", "allowed", preview);
            assertEquals(200, shown.statusCode());
            assertTrue(shown.body().contains(snapshot));
            assertTrue(shown.body().contains("昼食"));
            assertEquals(1, inspections.get());

            assertEquals(400, send(api, "POST", "allowed", commit.replace(snapshot, "")).statusCode());
            assertEquals(409, send(api, "POST", "allowed", commit.replace(snapshot, "b".repeat(64))).statusCode());
            assertEquals(0, writes.get());
            var saved = send(api, "POST", "allowed", commit);
            assertEquals(200, saved.statusCode());
            assertTrue(saved.body().contains(entry.id()));
            assertEquals(1, writes.get());
        }
    }

    private static HttpResponse<String> send(JournalApi api, String method, String bearer, String body)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + api.port() + JournalApi.PATH))
                .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body));
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
