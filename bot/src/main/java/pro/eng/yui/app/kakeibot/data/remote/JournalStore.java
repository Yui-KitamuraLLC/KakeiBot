package pro.eng.yui.app.kakeibot.data.remote;

import static pro.eng.yui.app.kakeibot.data.remote.GoogleSheets.SHEETS_URL;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import pro.eng.yui.app.kakeibot.domain.model.JournalEntry;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Posting;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Type;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;

public final class JournalStore {
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyMM", Locale.ROOT);
    private static final String OPERATION_KEY = "kakeibot.journal.operation";
    private static final String SEQUENCE_KEY = "kakeibot.journal.sequence";
    private static final int OPERATION_NAMESPACE = 1 << 30;
    private static final int TRANSACTION_SEQUENCE_NAMESPACE = 1 << 28;
    private static final int OPENING_SEQUENCE_NAMESPACE = 1 << 29;
    private static final int MAX_ATTEMPTS = 8;
    private static final String ROWS = GoogleSheets.encode("'" + SpreadsheetReports.LEDGER_TITLE + "'!A3:G");
    private final OpenJournal openJournal;
    private final OpenJournal readJournal;
    private final ReentrantLock writeLock = new ReentrantLock();

    public JournalStore(GoogleSheets sheets) {
        this(id -> new GoogleJournal(sheets, id, GoogleSheets.access(GoogleSheets.WRITE_SCOPE)),
                id -> new GoogleJournal(sheets, id, GoogleSheets.access(GoogleSheets.READ_ONLY_SCOPE)));
    }

    JournalStore(OpenJournal openJournal) {
        this(openJournal, openJournal);
    }

    private JournalStore(OpenJournal openJournal, OpenJournal readJournal) {
        this.openJournal = openJournal;
        this.readJournal = readJournal;
    }

    public Optional<JournalEntry> findById(String spreadsheetId, String transactionId)
            throws IOException, InterruptedException {
        return Optional.ofNullable(readJournal.open(spreadsheetId).rows().get(transactionId));
    }

    public List<JournalEntry> findByDateRange(String spreadsheetId, LocalDate start, LocalDate end)
            throws IOException, InterruptedException {
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("開始日は終了日以前を指定してください。");
        }
        return readJournal.open(spreadsheetId).rows().values().stream()
                .filter(entry -> !entry.date().isBefore(start) && !entry.date().isAfter(end))
                .sorted(Comparator.comparing(JournalEntry::date).thenComparing(JournalEntry::id))
                .toList();
    }

    public JournalEntry register(String spreadsheetId, String principal, JournalSubmission submission, String source)
            throws IOException, InterruptedException {
        return register(spreadsheetId, principal, submission, source, false).entry();
    }

    public Registration registerWithAccounts(String spreadsheetId, String principal, JournalSubmission submission,
                                             String source) throws IOException, InterruptedException {
        return register(spreadsheetId, principal, submission, source, true);
    }

    private Registration register(String spreadsheetId, String principal, JournalSubmission submission, String source,
                                  boolean includeAccountsOnReplay) throws IOException, InterruptedException {
        writeLock.lockInterruptibly();
        try {
            SheetAccess journal = openJournal.open(spreadsheetId);
            String key = submission.operationId().toString();
            String digest = fingerprint(principal, submission, source);
            int metadataId = operationMetadataId(key);
            LocalDate date = submission.date() == null ? LocalDate.now(JST) : submission.date();
            List<MasterAccount> accounts = null;
            Posting posting = null;
            int sheetId = -1;
            for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
                Slot slot = nextOperationSlot(journal, metadataId, key);
                if (slot.operation() != null) {
                    JournalEntry entry = replay(journal, slot.operation(), digest);
                    if (includeAccountsOnReplay && accounts == null) {
                        accounts = journal.accounts();
                    }
                    return new Registration(entry, accounts == null ? List.of() : accounts);
                }
                if (accounts == null) {
                    accounts = journal.accounts();
                    posting = submission.resolve(accounts);
                    journal.prepareReports(0);
                    sheetId = journal.sheetId();
                }
                Map<String, JournalEntry> entries = journal.rows();
                String id = nextId(entries, date, submission.type());
                JournalEntry entry = posting.entry(id, date, source);
                journal.prepareReports(entries.size() + 1);
                int status = journal.write(requests(sheetId, slot.id(), key, digest, entry));
                if (status == 200) {
                    return new Registration(entry, accounts);
                }
                if ((status != 400 && status != 409)
                        || (journal.metadata(slot.id()) == null && !journal.rows().containsKey(id))) {
                    throw new IOException("Google Sheets に仕訳を保存できませんでした。");
                }
            }
            throw new IOException("仕訳の登録が競合しました。同じ操作IDで再試行してください。");
        } finally {
            writeLock.unlock();
        }
    }

    private static Slot nextOperationSlot(SheetAccess journal, int start, String key)
            throws IOException, InterruptedException {
        for (int offset = 0; offset < MAX_ATTEMPTS; offset++) {
            int slot = OPERATION_NAMESPACE | ((start + offset) & (OPERATION_NAMESPACE - 1));
            DataObject metadata = journal.metadata(slot);
            if (metadata == null || (OPERATION_KEY.equals(metadata.getString("metadataKey"))
                    && metadata.getString("metadataValue", "").startsWith(key + " "))) {
                return new Slot(slot, metadata);
            }
        }
        throw new IOException("操作IDの保存領域を確保できませんでした。");
    }

    private static JournalEntry replay(SheetAccess journal, DataObject operation, String digest)
            throws IOException, InterruptedException {
        String[] marker = operation.getString("metadataValue", "").split(" ", -1);
        if (marker.length != 3) {
            throw new IOException("保存済みの操作を確認できませんでした。");
        }
        if (!marker[1].equals(digest)) {
            throw new OperationConflict();
        }
        JournalEntry entry = journal.rows().get(marker[2]);
        if (entry == null) {
            throw new IOException("保存済みの操作に対応する仕訳が見つかりませんでした。");
        }
        return entry;
    }

    static String nextId(Map<String, JournalEntry> entries, LocalDate date, Type type) throws IOException {
        String prefix = (type == Type.OPENING ? "INI-" : "TRN-") + MONTH.format(date);
        int sequence = entries.keySet().stream().filter(id -> id.startsWith(prefix))
                .mapToInt(id -> Integer.parseInt(id.substring(prefix.length()))).max().orElse(0) + 1;
        if (sequence > 9999) {
            throw new IOException("指定月の取引IDが上限に達しました。");
        }
        return prefix + String.format(Locale.ROOT, "%04d", sequence);
    }

    static DataArray requests(int sheetId, int operationId, String key, String digest, JournalEntry entry) {
        // Reserving both IDs in the same atomic batch protects retries even when a response was lost.
        int namespace = entry.id().startsWith("INI-") ? OPENING_SEQUENCE_NAMESPACE : TRANSACTION_SEQUENCE_NAMESPACE;
        int sequenceId = namespace | Integer.parseInt(entry.id().substring(4));
        return DataArray.empty().add(marker(operationId, OPERATION_KEY, key + " " + digest + " " + entry.id(), sheetId))
                .add(marker(sequenceId, SEQUENCE_KEY, entry.id(), sheetId)).add(JournalRows.append(sheetId, entry));
    }

    private static DataObject marker(int id, String key, String value, int sheetId) {
        DataObject metadata = DataObject.empty().put("metadataId", id).put("metadataKey", key)
                .put("metadataValue", value).put("location", DataObject.empty().put("sheetId", sheetId))
                .put("visibility", "PROJECT");
        return DataObject.empty().put("createDeveloperMetadata", DataObject.empty().put("developerMetadata", metadata));
    }

    private static int operationMetadataId(String key) {
        return OPERATION_NAMESPACE | (ByteBuffer.wrap(sha256(key)).getInt() & (OPERATION_NAMESPACE - 1));
    }

    private static String fingerprint(String principal, JournalSubmission submission, String source) {
        DataArray parts = DataArray.empty().add(principal).add(source).add(submission.type().name())
                .add(Objects.toString(submission.date(), "")).add(submission.amount()).add(submission.category())
                .add(submission.from()).add(submission.to()).add(submission.counterparty()).add(submission.memo());
        return HexFormat.of().formatHex(sha256(parts.toString()));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record Slot(int id, DataObject operation) {}

    public record Registration(JournalEntry entry, List<MasterAccount> accounts) {}

    @FunctionalInterface
    interface OpenJournal {
        SheetAccess open(String id) throws IOException, InterruptedException;
    }

    interface SheetAccess {
        DataObject metadata(int id) throws IOException, InterruptedException;

        List<MasterAccount> accounts() throws IOException, InterruptedException;

        int sheetId() throws IOException, InterruptedException;

        Map<String, JournalEntry> rows() throws IOException, InterruptedException;

        int write(DataArray requests) throws IOException, InterruptedException;

        default void prepareReports(int entries) throws IOException, InterruptedException {}
    }

    private record GoogleJournal(GoogleSheets sheets, String id, GoogleSheets.Access access) implements SheetAccess {
        @Override
        public DataObject metadata(int metadataId) throws IOException, InterruptedException {
            HttpResponse<String> response = sheets.get(SHEETS_URL + id + "/developerMetadata/" + metadataId, access.token());
            if (response.statusCode() == 404) {
                return null;
            }
            if (response.statusCode() != 200) {
                throw new IOException("保存済みの操作を確認できませんでした。");
            }
            return DataObject.fromJson(response.body());
        }

        @Override
        public List<MasterAccount> accounts() throws IOException, InterruptedException {
            return sheets.readMaster(id, access.token());
        }

        @Override
        public int sheetId() throws IOException, InterruptedException {
            DataArray tabs = sheets.read(SHEETS_URL + id + "?fields=sheets(properties(sheetId,title))", access.token())
                    .getArray("sheets");
            for (int index = 0; index < tabs.length(); index++) {
                DataObject properties = tabs.getObject(index).getObject("properties");
                if (SpreadsheetReports.LEDGER_TITLE.equals(properties.getString("title"))) {
                    return properties.getInt("sheetId", 0);
                }
            }
            throw new IOException("連携先に「仕訳原本」がありません。");
        }

        @Override
        public Map<String, JournalEntry> rows() throws IOException, InterruptedException {
            DataObject values = sheets.read(SHEETS_URL + id + "/values/" + ROWS
                    + "?valueRenderOption=UNFORMATTED_VALUE", access.token());
            return JournalRows.read(values.optArray("values").orElseGet(DataArray::empty));
        }

        @Override
        public int write(DataArray requests) throws IOException, InterruptedException {
            return sheets.batchUpdate(SHEETS_URL + id, access.token(), requests);
        }

        @Override
        public void prepareReports(int entries) throws IOException, InterruptedException {
            sheets.prepareReports(id, access, entries);
        }
    }

    public static final class OperationConflict extends RuntimeException {}

    public static final class ReportConflict extends IOException {
        ReportConflict(String message) {
            super(message);
        }
    }
}
