package pro.eng.yui.app.kakeibot.data.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.junit.jupiter.api.Test;

import pro.eng.yui.app.kakeibot.domain.model.JournalEntry;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore.Correction;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Type;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;

final class JournalStoreTest {
    @Test
    void reservesBothIdsAndWritesTheReceiptLinkInOneBatch() {
        JournalEntry entry = new JournalEntry("TRN-26120001", LocalDate.of(2026, 12, 2),
                "FOOD", "CASH", 1200, "=memo", "Discord",
                "https://discord.com/channels/1/2/3");
        DataArray batch = JournalStore.requests(9, 1_100_000_000, "operation", "hash", entry);
        assertEquals(3, batch.length());
        var operation = batch.getObject(0).getObject("createDeveloperMetadata").getObject("developerMetadata");
        var sequence = batch.getObject(1).getObject("createDeveloperMetadata").getObject("developerMetadata");
        assertEquals("operation hash TRN-26120001", operation.getString("metadataValue"));
        assertEquals("TRN-26120001", sequence.getString("metadataValue"));
        assertNotEquals(operation.getInt("metadataId"), sequence.getInt("metadataId"));
        var append = batch.getObject(2).getObject("appendCells");
        assertEquals(9, append.getInt("sheetId"));
        DataArray cells = append.getArray("rows").getObject(0).getArray("values");
        assertEquals(8, cells.length());
        assertEquals(entry.receiptUrl(), cells.getObject(7).getObject("userEnteredValue").getString("stringValue"));
        assertEquals(1200, cells.getObject(4).getObject("userEnteredValue").getLong("numberValue"));
        assertEquals("=memo", cells.getObject(5).getObject("userEnteredValue").getString("stringValue"));
    }

    @Test
    void readsExistingRowsAndNumbersByTransactionMonth() throws Exception {
        DataArray rows = DataArray.fromJson("""
                [["取引ID","取引日","借方科目","貸方科目","金額","メモ","入力元"],[],
                 ["TRN-26120001","2026-12-02","FOOD","CASH",1200,"","Discord"]]
                """);
        Map<String, JournalEntry> entries = JournalRows.read(rows);
        assertEquals(LocalDate.of(2026, 12, 2), entries.get("TRN-26120001").date());
        assertEquals("", entries.get("TRN-26120001").receiptUrl());
        var updated = DataArray.empty().add(DataArray.fromCollection(SpreadsheetLayout.JOURNAL_HEADERS));
        updated.add(DataArray.fromCollection(rows.getArray(2).toList()).add("https://discord.com/channels/1/2/3"));
        assertEquals("https://discord.com/channels/1/2/3", JournalRows.read(updated).get("TRN-26120001").receiptUrl());
        assertEquals("TRN-26120002", JournalStore.nextId(entries, LocalDate.of(2026, 12, 3), Type.OUT));
        assertEquals("TRN-26110001", JournalStore.nextId(entries, LocalDate.of(2026, 11, 3), Type.OUT));
        assertThrows(IOException.class, () -> JournalRows.read(rows.add(rows.getArray(2))));
    }

    @Test
    void readsByIdAndReturnsInclusiveDateRangesInDateAndIdOrder() throws Exception {
        LocalDate start = LocalDate.of(2026, 12, 2);
        LocalDate end = start.plusDays(2);
        var book = new Book();
        book.rawRows = DataArray.fromJson("""
                [["取引ID","取引日","借方科目","貸方科目","金額","メモ","入力元"],
                 ["TRN-26120004","2026-12-04","FOOD","CASH",100,"月末","Discord"],
                 [],
                 ["TRN-26120002","2026-12-02","FOOD","CASH",300,"同日","Discord"],
                 ["TRN-26120003","2026-12-05","CASH","PENSION",200,"","スプレッドシート"],
                 ["TRN-26120001","2026-12-02","CASH","SALARY",500,"","スプレッドシート"]]
                """);
        var store = new JournalStore(id -> book);
        assertEquals("月末", store.findById("book", "TRN-26120004").orElseThrow().memo());
        assertTrue(store.findById("book", "TRN-26129999").isEmpty());
        assertEquals(List.of("TRN-26120001", "TRN-26120002", "TRN-26120004"),
                store.findByDateRange("book", start, end).stream().map(JournalEntry::id).toList());
        assertEquals(2, store.findByDateRange("book", start, start).size());
        assertTrue(store.findByDateRange("book", start.minusDays(1), start.minusDays(1)).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> store.findByDateRange("book", end, start));
    }

    @Test
    void lookupPropagatesReadFailuresAndRejectsMalformedRows() {
        LocalDate date = LocalDate.of(2026, 12, 2);
        var failure = new IOException("Sheets read failed");
        var unavailable = new JournalStore(id -> { throw failure; });
        assertSame(failure, assertThrows(IOException.class, () -> unavailable.findById("book", "TRN-26120001")));
        assertSame(failure, assertThrows(IOException.class, () -> unavailable.findByDateRange("book", date, date)));
        var book = new Book();
        book.rawRows = DataArray.fromJson("""
                [["取引ID","取引日","借方科目","貸方科目","金額","メモ","入力元"],
                 ["TRN-26120001","2026-12-02","FOOD","CASH",-100,"","Discord"]]
                """);
        var malformed = new JournalStore(id -> book);
        assertThrows(IOException.class, () -> malformed.findById("book", "TRN-26120001"));
        assertThrows(IOException.class, () -> malformed.findByDateRange("book", date, date));
    }

    @Test
    void sharesTheLedgerAndRetryBehaviorBetweenDiscordAndSpreadsheet() throws Exception {
        var book = new Book();
        var store = new JournalStore(id -> {
            assertEquals("linked", id);
            return book;
        });
        var request = submission(UUID.randomUUID(), 1200);
        var discord = store.registerWithAccounts("linked", "discord-user", request, "Discord").entry();
        var sheetRequest = new JournalSubmission(UUID.randomUUID(), Type.OUT, request.date(),
                1200, "FOOD", "LOAN", "", "", "");
        var sheet = store.register("linked", "sheet-user", sheetRequest, "スプレッドシート");
        assertEquals("TRN-26120001", discord.id());
        assertEquals("TRN-26120002", sheet.id());
        assertEquals("Discord", discord.source());
        assertEquals("スプレッドシート", sheet.source());
        assertEquals("FOOD", sheet.debit());
        assertEquals("LOAN", sheet.credit());
        assertEquals(discord, store.registerWithAccounts("linked", "discord-user", request, "Discord").entry());
        assertEquals(sheet, store.register("linked", "sheet-user", sheetRequest, "スプレッドシート"));
        assertEquals(List.of(discord, sheet), store.findByDateRange("linked", request.date(), request.date()));
        assertEquals(2, book.writeCalls);
    }

    @Test
    void validatesBothSourcesBeforePreparingReportsOrWriting() {
        var book = new Book();
        var store = new JournalStore(id -> book);
        var invalid = new JournalSubmission(UUID.randomUUID(), Type.OUT, LocalDate.of(2026, 12, 2),
                1200, "SALARY", "CASH", "", "", "");
        var discord = assertThrows(IllegalArgumentException.class,
                () -> store.registerWithAccounts("book", "discord-user", invalid, "Discord"));
        var sheet = assertThrows(IllegalArgumentException.class,
                () -> store.register("book", "sheet-user", invalid, "スプレッドシート"));
        assertTrue(discord.getMessage().contains("費目"));
        assertEquals(discord.getMessage(), sheet.getMessage());
        assertEquals(0, book.reportPreparations);
        assertEquals(0, book.writeCalls);
    }

    @Test
    void postsOpeningBalancesAndNumbersThemSeparatelyFromTransactions() throws Exception {
        var date = LocalDate.of(2026, 12, 2);
        var book = new Book();
        var store = new JournalStore(id -> book);
        var cash = new JournalSubmission(UUID.randomUUID(), Type.OPENING, date, 1000,
                "", "", "CASH", "", "");
        var loan = new JournalSubmission(UUID.randomUUID(), Type.OPENING, date, 200,
                "", "", "LOAN", "", "");
        var zero = new JournalSubmission(UUID.randomUUID(), Type.OPENING, date.plusMonths(1), 0,
                "", "", "CASH", "", "");
        var cashEntry = store.registerWithAccounts("book", "admin", cash, "Discord").entry();
        var normal = store.register("book", "user", submission(UUID.randomUUID(), 1200), "スプレッドシート");
        var loanEntry = store.register("book", "admin", loan, "スプレッドシート");
        var zeroEntry = store.register("book", "admin", zero, "Discord");
        assertEquals("INI-26120001", cashEntry.id());
        assertEquals("CASH", cashEntry.debit());
        assertEquals(JournalSubmission.OPENING_EQUITY, cashEntry.credit());
        assertEquals("TRN-26120001", normal.id());
        assertEquals("INI-26120002", loanEntry.id());
        assertEquals(JournalSubmission.OPENING_EQUITY, loanEntry.debit());
        assertEquals("LOAN", loanEntry.credit());
        assertEquals("INI-27010001", zeroEntry.id());
        assertEquals(0, zeroEntry.amount());
        assertEquals(cashEntry, store.registerWithAccounts("book", "admin", cash, "Discord").entry());
        assertEquals(4, book.writeCalls);
        assertThrows(IllegalArgumentException.class, () -> new JournalSubmission(UUID.randomUUID(), Type.OPENING,
                null, 0, "", "", "CASH", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new JournalSubmission(UUID.randomUUID(), Type.OPENING,
                date, -1, "", "", "CASH", "", ""));
    }

    @Test
    void rejectedBatchLeavesNoRowOrReservation() throws Exception {
        var book = new Book();
        var store = new JournalStore(id -> book);
        var request = submission(UUID.randomUUID(), 1200);
        book.rejectWrite = true;
        assertThrows(IOException.class, () -> store.register("book", "user", request, "Discord"));
        assertTrue(book.entries.isEmpty());
        assertTrue(book.markers.isEmpty());
        book.rejectWrite = false;
        assertEquals("TRN-26120001", store.register("book", "user", request, "Discord").id());
    }

    @Test
    void replaysTheCommittedEntryAfterLosingTheResponse() throws Exception {
        var book = new Book();
        book.loseResponse = true;
        var first = new JournalStore(id -> book);
        var restarted = new JournalStore(id -> book);
        UUID key = UUID.randomUUID();
        JournalSubmission request = submission(key, 1200);
        assertThrows(IOException.class, () -> first.register("book", "123", request, "スプレッドシート"));
        assertEquals("TRN-26120001", restarted.register("book", "123", request, "スプレッドシート").id());
        var registration = restarted.registerWithAccounts("book", "123", request, "スプレッドシート");
        assertEquals("TRN-26120001", registration.entry().id());
        assertEquals(book.accounts(), registration.accounts());
        assertThrows(JournalStore.OperationConflict.class,
                () -> restarted.register("book", "123", submission(key, 1201), "スプレッドシート"));
        assertEquals(1, book.rows().size());
    }

    @Test
    void retriesAContendedSequenceWithoutCreatingDuplicateIds() throws Exception {
        var book = new Book();
        var start = new CyclicBarrier(2);
        book.beforeFirstWrites = start;
        var first = new JournalStore(id -> book);
        var second = new JournalStore(id -> book);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = workers.submit(() -> first.register("book", "123",
                    submission(UUID.randomUUID(), 1200), "スプレッドシート"));
            var right = workers.submit(() -> second.register("book", "123",
                    submission(UUID.randomUUID(), 1200), "スプレッドシート"));
            assertNotEquals(left.get(10, TimeUnit.SECONDS).id(), right.get(10, TimeUnit.SECONDS).id());
        }
        assertEquals(2, book.rows().size());
    }

    @Test
    void correctsInPlaceAndRemovesTheOriginalFromReportsAfterCancellation() throws Exception {
        var book = new Book();
        var store = new JournalStore(id -> book);
        var registration = new JournalSubmission(UUID.randomUUID(), Type.OUT, LocalDate.of(2026, 12, 2),
                1200, "FOOD", "CASH", "", "", "昼食", "https://discord.com/channels/1/2/3");
        var original = store.register("book", "user", registration, "Discord");
        assertEquals(registration.receiptUrl(), original.receiptUrl());
        assertEquals(original, store.register("book", "user", registration, "Discord"));
        var changedLink = new JournalSubmission(registration.operationId(), Type.OUT, registration.date(),
                1200, "FOOD", "CASH", "", "", "昼食", "https://discord.com/channels/1/2/4");
        assertThrows(JournalStore.OperationConflict.class,
                () -> store.register("book", "user", changedLink, "Discord"));
        var target = store.inspect("book", original.id());
        var update = new Correction(800L, "TRANSPORT", "LOAN", "", null);
        UUID correctionId = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> store.amend("book", "editor", UUID.randomUUID(),
                original.id(), target.snapshot(), new Correction(-1L, "", "", "", null)));
        assertEquals(1, book.writeCalls);
        assertEquals(original.id(), store.amend("book", "editor", correctionId, original.id(), target.snapshot(), update));
        assertEquals(original.id(), store.amend("book", "editor", correctionId, original.id(), target.snapshot(), update));
        var revised = store.findById("book", original.id()).orElseThrow();
        assertEquals(original.date(), revised.date());
        assertEquals(original.source(), revised.source());
        assertEquals(original.memo(), revised.memo());
        assertEquals(original.receiptUrl(), revised.receiptUrl());
        assertEquals("TRANSPORT", revised.debit());
        assertEquals("LOAN", revised.credit());
        assertEquals(BigInteger.valueOf(800), store.spending("book", original.date(), original.date()).total());
        assertThrows(JournalStore.TransactionChanged.class, () -> store.amend("book", "editor", UUID.randomUUID(),
                original.id(), target.snapshot(), null));

        String snapshot = store.inspect("book", original.id()).snapshot();
        UUID cancelId = UUID.randomUUID();
        book.loseResponse = true;
        assertEquals(original.id(), store.amend("book", "editor", cancelId, original.id(), snapshot, null));
        assertEquals(original.id(), store.amend("book", "editor", cancelId, original.id(), snapshot, null));
        assertTrue(store.findById("book", original.id()).isEmpty());
        assertEquals(BigInteger.ZERO, store.spending("book", original.date(), original.date()).total());
        assertThrows(JournalStore.TransactionMissing.class, () -> store.inspect("book", original.id()));
        assertThrows(JournalStore.OperationConflict.class, () -> store.register("book", "user", registration, "Discord"));
        assertEquals("TRN-26120002", store.register("book", "user", submission(UUID.randomUUID(), 1500), "Discord").id());
    }

    @Test
    void keepsDatedBalancesAndUpdatesOnlyTheSameDay() throws Exception {
        var book = new Book();
        var store = new JournalStore(id -> book);
        var first = LocalDate.of(2026, 12, 1);
        var middle = first.plusDays(14);
        var end = first.plusDays(19);
        var before = new JournalSubmission(UUID.randomUUID(), Type.OPENING, first, 500,
                "", "", "CASH", "", "");
        var after = new JournalSubmission(UUID.randomUUID(), Type.OPENING, middle, 300,
                "", "", "CASH", "", "");
        assertEquals("INI-26120001", store.setOpening("book", "admin", before, null));
        assertEquals("INI-26120002", store.setOpening("book", "admin", after, null));
        var report = store.report("book", first, end, end);
        assertEquals(BigInteger.valueOf(300), report.cashToday());
        var cash = report.balances().stream().filter(b -> b.account().id().equals("CASH")).findFirst().orElseThrow();
        assertEquals(BigInteger.valueOf(300), cash.amount());
        assertEquals(BigInteger.valueOf(-200), cash.change());
        var prior = store.findOpening("book", "CASH", middle).orElseThrow();
        var correction = new JournalSubmission(UUID.randomUUID(), Type.OPENING, middle, 0,
                "", "", "CASH", "", "");
        assertThrows(JournalStore.TransactionChanged.class, () -> store.setOpening("book", "admin", correction, null));
        assertEquals("INI-26120002", store.setOpening("book", "admin", correction, prior));
        assertEquals("INI-26120002", store.setOpening("book", "admin", correction, prior));
        assertEquals(0, store.findOpening("book", "CASH", middle).orElseThrow().amount());
        assertEquals(500, store.findOpening("book", "CASH", first).orElseThrow().amount());
        assertEquals(2, book.rows().size());
        assertEquals(BigInteger.ZERO, store.spending("book", first, end).total());
    }

    @Test
    void expenseTotalsUseTheOriginalDateAndExcludeTransfersAndOpeningBalances() throws Exception {
        var book = new Book();
        var store = new JournalStore(id -> book);
        book.rawRows = DataArray.fromJson("""
                [["取引ID","取引日","借方科目","貸方科目","金額","メモ","入力元"],
                 ["TRN-26120001","2026-12-01","FOOD","CASH",1200,"","Discord"],
                 ["FIX-26120001","2027-01-02","FOOD","CARD",900,"","Discord"],
                 ["TRN-26120002","2026-12-31","TRANSPORT","CARD",800,"","Discord"],
                 ["TRN-26120003","2026-12-02","CARD","CASH",800,"","Discord"],
                 ["TRN-26120004","2026-12-05","CASH","LOAN",700,"","Discord"],
                 ["TRN-26120005","2026-12-06","LOAN","CASH",500,"","Discord"],
                 ["INI-26120001","2026-12-01","CASH","開始残高繰越",500,"","Discord"],
                 ["TRN-27010001","2027-01-01","FOOD","CASH",400,"","Discord"]]
                """);
        var total = store.spending("book", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        assertEquals(BigInteger.valueOf(1700), total.total());
        assertEquals(List.of("FOOD", "TRANSPORT"), total.lines().stream().map(line -> line.id()).toList());
        assertEquals(BigInteger.valueOf(900), total.lines().getFirst().amount());
    }

    private static JournalSubmission submission(UUID operationId, long amount) {
        return new JournalSubmission(operationId, JournalSubmission.Type.OUT, LocalDate.of(2026, 12, 2),
                amount, "FOOD", "CASH", "", "", "昼食");
    }

    private static final class Book implements JournalStore.SheetAccess {
        private final Map<Integer, DataObject> markers = new HashMap<>();
        private final Map<String, JournalRows.Row> entries = new HashMap<>();
        private boolean loseResponse;
        private CyclicBarrier beforeFirstWrites;
        private DataArray rawRows;
        private boolean rejectWrite;
        private int writeCalls;
        private int reportPreparations;

        @Override
        public synchronized DataObject metadata(int id) {
            return markers.get(id);
        }

        @Override
        public List<MasterAccount> accounts() {
            return Stream.concat(MasterAccount.PRESETS.stream(),
                    Stream.of(new MasterAccount("LOAN", "借入金", MasterAccount.Kind.LOAN, true))).toList();
        }

        @Override
        public int sheetId() {
            return 9;
        }

        @Override
        public synchronized Map<String, JournalRows.Row> indexedRows() throws IOException {
            return rawRows == null ? Map.copyOf(entries) : JournalRows.indexed(rawRows);
        }

        @Override
        public synchronized void prepareReports(int entries) {
            reportPreparations++;
        }

        @Override
        public int write(DataArray requests) throws IOException, InterruptedException {
            CyclicBarrier barrier = beforeFirstWrites;
            if (barrier != null && entriesEmpty()) {
                try {
                    barrier.await(5, TimeUnit.SECONDS);
                } catch (BrokenBarrierException | TimeoutException failure) {
                    throw new IOException(failure);
                }
            }
            return commit(requests);
        }

        private synchronized boolean entriesEmpty() {
            return entries.isEmpty();
        }

        private synchronized int commit(DataArray requests) throws IOException {
            writeCalls++;
            if (rejectWrite) {
                return 400;
            }
            Map<Integer, DataObject> additions = new HashMap<>();
            for (int i = 0; i < requests.length(); i++) {
                var update = requests.getObject(i).optObject("createDeveloperMetadata");
                if (update.isPresent()) {
                    var metadata = update.orElseThrow().getObject("developerMetadata");
                    int id = metadata.getInt("metadataId");
                    if (markers.containsKey(id) || additions.putIfAbsent(id, metadata) != null) {
                        return 400;
                    }
                }
            }
            markers.putAll(additions);
            for (int i = 0; i < requests.length(); i++) {
                var request = requests.getObject(i);
                var append = request.optObject("appendCells");
                var replace = request.optObject("updateCells");
                if (append.isPresent()) {
                    int row = entries.values().stream().mapToInt(JournalRows.Row::index).max().orElse(2) + 1;
                    putAt(row, append.orElseThrow().getArray("rows"));
                } else if (replace.isPresent()) {
                    DataObject change = replace.orElseThrow();
                    int row = change.getObject("range").getInt("startRowIndex");
                    entries.values().removeIf(existing -> existing.index() == row);
                    putAt(row, change.getArray("rows"));
                }
            }
            if (loseResponse) {
                loseResponse = false;
                throw new IOException("The write was committed before the response was lost");
            }
            return 200;
        }

        private void putAt(int rowIndex, DataArray rows) {
            if (rows.isEmpty()) {
                return;
            }
            var cells = rows.getObject(0).getArray("values");
            var entry = new JournalEntry(value(cells, 0), LocalDate.parse(value(cells, 1)), value(cells, 2),
                    value(cells, 3), cells.getObject(4).getObject("userEnteredValue").getLong("numberValue"),
                    value(cells, 5), value(cells, 6), value(cells, 7));
            entries.put(entry.id(), new JournalRows.Row(rowIndex, entry));
        }

        private static String value(DataArray cells, int index) {
            return cells.getObject(index).getObject("userEnteredValue").getString("stringValue");
        }
    }
}
