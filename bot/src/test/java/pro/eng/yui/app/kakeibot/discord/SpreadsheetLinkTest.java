package pro.eng.yui.app.kakeibot.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pro.eng.yui.app.kakeibot.data.local.SpreadsheetConfig;
import pro.eng.yui.app.kakeibot.data.remote.GoogleSheets.LinkCheck;

final class SpreadsheetLinkTest {
    @TempDir
    Path stateDirectory;

    @Test
    void offersNoInitializationForUnreadableSpreadsheet() throws IOException {
        SpreadsheetConfig config = existingLink();
        SpreadsheetLink flow = new SpreadsheetLink(config, id -> new LinkCheck("権限エラー", false),
                id -> fail("Must not start initialization"), id -> fail("Must not add instructions"));
        SpreadsheetLink.Response response = flow.select("new");
        assertNull(response.setupToken());
        assertEquals("権限エラー", response.message());
        assertEquals("old", config.currentId());
    }

    @Test
    void cancelsWithoutWritingAndRejectsTheReplayedButton() throws IOException {
        SpreadsheetConfig config = existingLink();
        SpreadsheetLink flow = new SpreadsheetLink(config, id -> new LinkCheck("タブ不足", true),
                id -> fail("Cancellation or replay must not write"), id -> fail("Must not add instructions"));
        String token = flow.select("new").setupToken();
        assertNotNull(token);
        assertTrue(flow.choose(token, false).contains("キャンセル"));
        assertTrue(flow.choose(token, true).contains("無効"));
        assertEquals("old", config.currentId());
    }

    @Test
    void keepsSavedLinkOnFailureAndSavesItAfterSuccessfulInitialization() throws IOException {
        SpreadsheetConfig config = existingLink();
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger instructions = new AtomicInteger();
        SpreadsheetLink flow = new SpreadsheetLink(config, id -> new LinkCheck("タブ不足", true), id -> {
            assertEquals("new", id);
            return attempts.getAndIncrement() == 0 ? "再照合に失敗" : null;
        }, id -> instructions.incrementAndGet());
        assertEquals("再照合に失敗", flow.choose(flow.select("new").setupToken(), true));
        assertEquals("old", config.currentId());
        assertEquals(0, instructions.get());
        assertTrue(flow.choose(flow.select("new").setupToken(), true).contains("保存しました"));
        assertEquals("new", config.currentId());
        assertEquals(1, instructions.get());
    }

    @Test
    void rejectsAnOldConfirmationAfterASeparateSelection() throws IOException {
        SpreadsheetConfig config = existingLink();
        SpreadsheetLink flow = new SpreadsheetLink(config,
                id -> id.equals("valid") ? new LinkCheck(null, false) : new LinkCheck("タブ不足", true),
                id -> fail("An earlier confirmation cannot replace a newer selection"), id -> {});
        String token = flow.select("new").setupToken();
        assertNull(flow.select("valid").setupToken());
        assertTrue(flow.choose(token, true).contains("無効"));
        assertEquals("valid", config.currentId());
    }

    @Test
    void attemptsOptionalInstructionsWithoutPromptAndKeepsTheLinkWhenTheyFail() throws IOException {
        SpreadsheetConfig config = existingLink();
        AtomicInteger attempts = new AtomicInteger();
        SpreadsheetLink flow = new SpreadsheetLink(config, id -> new LinkCheck(null, false),
                id -> fail("The instructions tab must not prompt for initialization"), id -> {
                    assertEquals("new", id);
                    attempts.incrementAndGet();
                    throw new IOException("Service account is a viewer");
                });
        var response = flow.select("new");
        assertNull(response.setupToken());
        assertTrue(response.message().contains("保存しました"));
        assertEquals("new", config.currentId());
        assertEquals(1, attempts.get());
    }

    private SpreadsheetConfig existingLink() throws IOException {
        SpreadsheetConfig config = new SpreadsheetConfig(stateDirectory);
        config.save("old");
        return config;
    }
}
