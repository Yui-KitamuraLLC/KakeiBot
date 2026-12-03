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
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import pro.eng.yui.app.kakeibot.domain.model.JournalEntry;
import pro.eng.yui.app.kakeibot.domain.model.JournalListing;
import pro.eng.yui.app.kakeibot.domain.model.JournalReport;
import pro.eng.yui.app.kakeibot.domain.model.JournalSpending;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Posting;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Type;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification;
import pro.eng.yui.app.kakeibot.data.remote.JournalRows.Row;

public final class JournalStore {
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyMM", Locale.ROOT);
    private static final String OPERATION_KEY = "kakeibot.journal.operation";
    private static final String SEQUENCE_KEY = "kakeibot.journal.sequence";
    private static final int OPERATION_NAMESPACE = 1 << 30;
    private static final int TRANSACTION_SEQUENCE_NAMESPACE = 1 << 28;
    private static final int OPENING_SEQUENCE_NAMESPACE = 1 << 29;
    private static final int MAX_ATTEMPTS = 8;
    private static final String LEDGER_RANGE = "'" + SpreadsheetReports.LEDGER_TITLE + "'!A3:";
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

    public JournalSpending spending(String spreadsheetId, LocalDate start, LocalDate end)
            throws IOException, InterruptedException {
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("開始日は終了日以前を指定してください。");
        }
        SheetAccess journal = readJournal.open(spreadsheetId);
        return JournalSpending.sum(journal.rows(), journal.accounts(), start, end);
    }

    public JournalReport report(String spreadsheetId, LocalDate start, LocalDate end, LocalDate today)
            throws IOException, InterruptedException {
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("開始日は終了日以前を指定してください。");
        }
        SheetAccess journal = readJournal.open(spreadsheetId);
        return JournalReport.summarize(journal.rows(), journal.accounts(), start, end, today);
    }

    public JournalListing listing(String spreadsheetId, LocalDate start, LocalDate end, String category)
            throws IOException, InterruptedException {
        SheetAccess journal = readJournal.open(spreadsheetId);
        return JournalListing.select(journal.rows(), journal.accounts(), start, end, category);
    }

    public CorrectionTarget inspect(String spreadsheetId, String transactionId)
            throws IOException, InterruptedException {
        validateTransactionId(transactionId);
        SheetAccess journal = readJournal.open(spreadsheetId);
        return target(journal.indexedRows(), transactionId).describe(journal.accounts());
    }

    public String amend(String spreadsheetId, String principal, UUID operationId, String transactionId,
                        String expected, Correction correction) throws IOException, InterruptedException {
        validateTransactionId(transactionId);
        writeLock.lockInterruptibly();
        try {
            SheetAccess journal = openJournal.open(spreadsheetId);
            String key = operationId.toString();
            String digest = hash(DataArray.empty().add("amend").add(principal).add(transactionId)
                    .add(expected).add(Objects.toString(correction)).toString());
            Slot slot = nextOperationSlot(journal, operationMetadataId(key), key);
            if (slot.operation() != null) {
                return recordedId(slot.operation(), digest);
            }
            journal.prepareReports(0);
            Target target = target(journal.indexedRows(), transactionId);
            verifySnapshot(expected, target.snapshot());
            JournalEntry replacement = null;
            if (correction != null) {
                List<MasterAccount> accounts = journal.accounts();
                var current = target.describe(accounts);
                replacement = correction.preview(current, accounts);
            }
            int sheetId = journal.sheetId();
            DataArray requests = changeRequests(sheetId, slot, key, digest, transactionId);
            if (journal.metadata(sequenceMetadataId(transactionId)) == null) {
                requests.add(sequenceMarker(sheetId, transactionId));
            }
            requests.add(JournalRows.replace(sheetId, target.original().index(), replacement));
            if (target.legacy() != null) {
                requests.add(JournalRows.replace(sheetId, target.legacy().index(), null));
            }
            return commitChange(journal, slot, key, digest, transactionId, requests);
        } finally {
            writeLock.unlock();
        }
    }

    public Optional<JournalEntry> findOpening(String spreadsheetId, String accountId)
            throws IOException, InterruptedException {
        return opening(readJournal.open(spreadsheetId).indexedRows(), accountId).map(Row::entry);
    }

    public String setOpening(String spreadsheetId, String principal, JournalSubmission submission,
                             JournalEntry expected) throws IOException, InterruptedException {
        if (submission.type() != Type.OPENING) {
            throw new IllegalArgumentException("開始残高の入力を確認してください。");
        }
        writeLock.lockInterruptibly();
        try {
            SheetAccess journal = openJournal.open(spreadsheetId);
            String key = submission.operationId().toString();
            String digest = hash(DataArray.empty().add("opening").add(fingerprint(principal, submission, "Discord"))
                    .add(snapshot(expected)).toString());
            Slot slot = nextOperationSlot(journal, operationMetadataId(key), key);
            if (slot.operation() != null) {
                return recordedId(slot.operation(), digest);
            }
            Posting posting = submission.resolve(journal.accounts());
            journal.prepareReports(0);
            var rows = journal.indexedRows();
            Row current = opening(rows, submission.to()).orElse(null);
            verifySnapshot(snapshot(expected), snapshot(current == null ? null : current.entry()));
            LocalDate date = submission.date();
            String id = current != null && MONTH.format(date).equals(MONTH.format(current.entry().date()))
                    ? current.entry().id() : reserveNextId(journal, JournalRows.entries(rows), date, Type.OPENING);
            JournalEntry entry = posting.entry(id, date, "Discord");
            int sheetId = journal.sheetId();
            DataArray requests = changeRequests(sheetId, slot, key, digest, id);
            if (current == null || !current.entry().id().equals(id)) {
                requests.add(sequenceMarker(sheetId, id));
            }
            if (current == null) {
                journal.prepareReports(rows.size() + 1);
                requests.add(JournalRows.append(sheetId, entry));
            } else {
                if (!current.entry().id().equals(id) && journal.metadata(sequenceMetadataId(current.entry().id())) == null) {
                    requests.add(sequenceMarker(sheetId, current.entry().id()));
                }
                requests.add(JournalRows.replace(sheetId, current.index(), entry));
            }
            return commitChange(journal, slot, key, digest, id, requests);
        } finally {
            writeLock.unlock();
        }
    }

    private static Optional<Row> opening(Map<String, Row> rows, String accountId) throws IOException {
        var matches = rows.values().stream().filter(row -> {
            JournalEntry entry = row.entry();
            return entry.id().startsWith("INI-")
                    && (entry.debit().equals(accountId) || entry.credit().equals(accountId));
        }).toList();
        if (matches.size() > 1) {
            throw new IOException("この口座には複数の開始残高があります。仕訳原本を確認してください。");
        }
        return matches.stream().findFirst();
    }

    private static void validateTransactionId(String id) {
        if (!id.matches("TRN-[0-9]{2}(0[1-9]|1[0-2])[0-9]{4}") || id.endsWith("0000")) {
            throw new IllegalArgumentException("通常取引の取引ID（TRN-YYMMNNNN）を指定してください。");
        }
    }

    private static Target target(Map<String, Row> rows, String transactionId) {
        Row original = rows.get(transactionId);
        if (original == null) {
            throw new TransactionMissing();
        }
        return new Target(original, rows.get("FIX-" + transactionId.substring(4)));
    }

    private static void verifySnapshot(String expected, String actual) {
        if (!actual.equals(expected)) {
            throw new TransactionChanged();
        }
    }

    private static DataArray changeRequests(int sheetId, Slot slot, String key, String digest, String id) {
        return DataArray.empty().add(marker(slot.id(), OPERATION_KEY, key + " " + digest + " " + id, sheetId));
    }

    private static String commitChange(SheetAccess journal, Slot slot, String key, String digest, String id,
                                       DataArray requests) throws IOException, InterruptedException {
        IOException uncertain = null;
        try {
            if (journal.write(requests) == 200) {
                return id;
            }
        } catch (IOException failure) {
            uncertain = failure;
        }
        // The same batch writes the receipt and the change. A different operation may have won the metadata slot.
        DataObject metadata = journal.metadata(slot.id());
        if (isOperation(metadata, key)) {
            return recordedId(metadata, digest);
        }
        throw new IOException("仕訳の変更結果を確認できませんでした。同じ操作を再試行してください。", uncertain);
    }

    private static String snapshot(JournalEntry entry) {
        if (entry == null) {
            return "";
        }
        DataArray values = DataArray.empty().add(entry.id()).add(entry.date().toString()).add(entry.debit())
                .add(entry.credit()).add(entry.amount()).add(entry.memo()).add(entry.source());
        return hashWithReceipt(values, entry.receiptUrl());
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
                String id = reserveNextId(journal, entries, date, submission.type());
                JournalEntry entry = posting.entry(id, date, source);
                journal.prepareReports(entries.size() + 1);
                int status = journal.write(requests(sheetId, slot.id(), key, digest, entry));
                if (status == 200) {
                    return new Registration(entry, accounts);
                }
                if ((status != 400 && status != 409)
                        || (journal.metadata(slot.id()) == null && journal.metadata(sequenceMetadataId(id)) == null)) {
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
            if (metadata == null || isOperation(metadata, key)) {
                return new Slot(slot, metadata);
            }
        }
        throw new IOException("操作IDの保存領域を確保できませんでした。");
    }

    private static boolean isOperation(DataObject metadata, String key) {
        return metadata != null && OPERATION_KEY.equals(metadata.getString("metadataKey", ""))
                && metadata.getString("metadataValue", "").startsWith(key + " ");
    }

    private static JournalEntry replay(SheetAccess journal, DataObject operation, String digest)
            throws IOException, InterruptedException {
        JournalEntry entry = journal.rows().get(recordedId(operation, digest));
        if (entry == null) {
            throw new OperationConflict();
        }
        return entry;
    }

    private static String recordedId(DataObject operation, String digest) throws IOException {
        if (!OPERATION_KEY.equals(operation.getString("metadataKey", ""))) {
            throw new OperationConflict();
        }
        String[] marker = operation.getString("metadataValue", "").split(" ", -1);
        if (marker.length != 3) {
            throw new IOException("保存済みの操作を確認できませんでした。");
        }
        if (!marker[1].equals(digest)) {
            throw new OperationConflict();
        }
        return marker[2];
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
        return DataArray.empty().add(marker(operationId, OPERATION_KEY, key + " " + digest + " " + entry.id(), sheetId))
                .add(sequenceMarker(sheetId, entry.id())).add(JournalRows.append(sheetId, entry));
    }

    private static String reserveNextId(SheetAccess journal, Map<String, JournalEntry> entries, LocalDate date,
                                        Type type) throws IOException, InterruptedException {
        String id = nextId(entries, date, type);
        String prefix = id.substring(0, 8);
        int sequence = Integer.parseInt(id.substring(8));
        // A cancellation clears the row but keeps its ID reservation.
        while (journal.metadata(sequenceMetadataId(id)) != null) {
            if (++sequence > 9999) {
                throw new IOException("指定月の取引IDが上限に達しました。");
            }
            id = prefix + String.format(Locale.ROOT, "%04d", sequence);
        }
        return id;
    }

    private static int sequenceMetadataId(String id) {
        int namespace = id.startsWith("INI-") ? OPENING_SEQUENCE_NAMESPACE : TRANSACTION_SEQUENCE_NAMESPACE;
        return namespace | Integer.parseInt(id.substring(4));
    }

    private static DataObject sequenceMarker(int sheetId, String id) {
        return marker(sequenceMetadataId(id), SEQUENCE_KEY, id, sheetId);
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
        return hashWithReceipt(parts, submission.receiptUrl());
    }

    private static String hashWithReceipt(DataArray parts, String receiptUrl) {
        if (!receiptUrl.isEmpty()) {
            parts.add(receiptUrl);
        }
        return hash(parts.toString());
    }

    private static String hash(String value) {
        return HexFormat.of().formatHex(sha256(value));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record Slot(int id, DataObject operation) {}

    private record Target(Row original, Row legacy) {
        String snapshot() {
            return hash(JournalStore.snapshot(original.entry())
                    + JournalStore.snapshot(legacy == null ? null : legacy.entry()));
        }

        CorrectionTarget describe(List<MasterAccount> accounts) {
            JournalEntry base = original.entry();
            JournalEntry current = legacy == null ? base : legacy.entry();
            JournalEntry displayed = new JournalEntry(base.id(), base.date(), current.debit(), current.credit(),
                    current.amount(), current.memo(), base.source(), base.receiptUrl());
            Classification debit = classification(accounts, current.debit());
            Classification credit = classification(accounts, current.credit());
            if (debit == Classification.EXPENSE) {
                return new CorrectionTarget(displayed, snapshot(), Type.OUT, current.debit(), current.credit(), "");
            }
            if (credit == Classification.REVENUE) {
                return new CorrectionTarget(displayed, snapshot(), Type.IN, current.credit(), "", current.debit());
            }
            return new CorrectionTarget(displayed, snapshot(), Type.MOVE, "", current.credit(), current.debit());
        }
    }

    private static Classification classification(List<MasterAccount> accounts, String id) {
        return accounts.stream().filter(account -> account.id().equals(id)).findFirst()
                .map(account -> account.kind().classification()).orElse(null);
    }

    public record CorrectionTarget(JournalEntry entry, String snapshot, Type type, String category, String from,
                                   String to) {}

    public record Correction(Long amount, String category, String from, String to, String memo) {
        public JournalEntry preview(CorrectionTarget current, List<MasterAccount> accounts) {
            JournalEntry original = current.entry();
            if (amount == null && category.isEmpty() && from.isEmpty() && to.isEmpty() && memo == null) {
                throw new IllegalArgumentException("訂正する項目を入力してください。");
            }
            var submission = new JournalSubmission(null, current.type(), original.date(),
                    amount == null ? original.amount() : amount,
                    category.isEmpty() ? current.category() : category,
                    from.isEmpty() ? current.from() : from, to.isEmpty() ? current.to() : to, "",
                    memo == null ? "" : memo);
            var posting = submission.resolve(accounts);
            return new JournalEntry(original.id(), original.date(), posting.debit(), posting.credit(),
                    posting.amount(), memo == null ? original.memo() : posting.memo(), original.source(),
                    original.receiptUrl());
        }
    }

    public record Registration(JournalEntry entry, List<MasterAccount> accounts) {}

    @FunctionalInterface
    interface OpenJournal {
        SheetAccess open(String id) throws IOException, InterruptedException;
    }

    interface SheetAccess {
        DataObject metadata(int id) throws IOException, InterruptedException;

        List<MasterAccount> accounts() throws IOException, InterruptedException;

        int sheetId() throws IOException, InterruptedException;

        Map<String, JournalRows.Row> indexedRows() throws IOException, InterruptedException;

        default Map<String, JournalEntry> rows() throws IOException, InterruptedException {
            return JournalRows.entries(indexedRows());
        }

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
        public Map<String, JournalRows.Row> indexedRows() throws IOException, InterruptedException {
            String valuesUrl = SHEETS_URL + id + "/values/";
            String raw = "?valueRenderOption=UNFORMATTED_VALUE";
            var response = sheets.get(valuesUrl + GoogleSheets.encode(LEDGER_RANGE + "H") + raw, access.token());
            // Before the receipt migration, the hidden journal can have exactly seven columns.
            DataObject values = response.statusCode() == 400
                    ? sheets.read(valuesUrl + GoogleSheets.encode(LEDGER_RANGE + "G") + raw, access.token())
                    : sheets.readResponse(response);
            return JournalRows.indexed(values.optArray("values").orElseGet(DataArray::empty));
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

    public static final class TransactionMissing extends RuntimeException {}

    public static final class TransactionChanged extends RuntimeException {}

    public static final class OperationConflict extends RuntimeException {}

    public static final class ReportConflict extends IOException {
        ReportConflict(String message) {
            super(message);
        }
    }
}
