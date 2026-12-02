package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pro.eng.yui.app.kakeibot.data.local.SpreadsheetConfig;
import pro.eng.yui.app.kakeibot.data.remote.GoogleSheets;
import pro.eng.yui.app.kakeibot.data.remote.GoogleSheets.LinkCheck;

final class SpreadsheetLink {
    private static final String SAVED = "スプレッドシートの構成を確認し、連携先を保存しました。";
    private static final String EXPIRED = "この選択肢は無効です。スプレッドシート設定を開き直してください。";
    private static final Logger LOGGER = LoggerFactory.getLogger(SpreadsheetLink.class);

    private final SpreadsheetConfig config;
    private final Check check;
    private final Initialize initialize;
    private final AddInstructions addInstructions;
    private final ReentrantLock lock = new ReentrantLock();
    private Pending pending;

    SpreadsheetLink(SpreadsheetConfig config, GoogleSheets sheets) {
        this(config, sheets::checkLayout, sheets::initializeLayout, id -> {
            try {
                sheets.prepareReports(id);
            } finally {
                try {
                    sheets.prepareInputRules(id);
                } finally {
                    sheets.addInstructions(id);
                }
            }
        });
    }

    SpreadsheetLink(SpreadsheetConfig config, Check check, Initialize initialize, AddInstructions addInstructions) {
        this.config = config;
        this.check = check;
        this.initialize = initialize;
        this.addInstructions = addInstructions;
    }

    Response select(String id) {
        lock.lock();
        try {
            pending = null;
            LinkCheck result = check.apply(id);
            if (result.message() == null) {
                saveLink(id);
                return new Response(SAVED, null);
            }
            if (!result.canInitialize()) {
                return new Response(result.message(), null);
            }
            pending = new Pending(UUID.randomUUID().toString(), id, config.currentId(),
                    Instant.now().plusSeconds(600));
            return new Response(result.message() + "\n不足しているタブを準備する場合は「新しく始める」を選んでください。",
                    pending.token());
        } catch (IOException failure) {
            return new Response("スプレッドシート設定を読み込みまたは保存できませんでした。", null);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return new Response("スプレッドシートの接続確認が中断されました。", null);
        } finally {
            lock.unlock();
        }
    }

    String choose(String token, boolean start) {
        lock.lock();
        try {
            if (pending == null || !pending.token().equals(token)) {
                return EXPIRED;
            }
            Pending choice = pending;
            pending = null;
            if (!Instant.now().isBefore(choice.expiresAt()) || !choice.previousId().equals(config.currentId())) {
                return EXPIRED;
            }
            if (!start) {
                return "スプレッドシートの初期化をキャンセルしました。";
            }
            String failure = initialize.apply(choice.id());
            if (failure != null) {
                return failure;
            }
            saveLink(choice.id());
            return "必要なシートの構成を確認し、連携先を保存しました。";
        } catch (IOException failure) {
            return "スプレッドシート設定を読み込みまたは保存できませんでした。";
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return "スプレッドシートの初期化が中断されました。";
        } finally {
            lock.unlock();
        }
    }

    private void saveLink(String id) throws IOException {
        config.save(id);
        try {
            addInstructions.apply(id);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("Spreadsheet reports, input rules or setup instructions could not be prepared.");
        }
    }

    record Response(String message, String setupToken) {}

    private record Pending(String token, String id, String previousId, Instant expiresAt) {}

    @FunctionalInterface
    interface Check {
        LinkCheck apply(String id) throws InterruptedException;
    }

    @FunctionalInterface
    interface Initialize {
        String apply(String id) throws InterruptedException;
    }

    @FunctionalInterface
    interface AddInstructions {
        void apply(String id) throws IOException, InterruptedException;
    }
}
