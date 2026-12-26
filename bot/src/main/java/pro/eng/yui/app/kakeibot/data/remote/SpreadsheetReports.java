package pro.eng.yui.app.kakeibot.data.remote;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification;

final class SpreadsheetReports {
    static final String LEDGER_TITLE = "仕訳原本";
    static final String LEDGER_MARKER = "kakeibot-ledger-v1";
    private static final String RECEIPT_MARKER = "kakeibot-receipt-v1";
    private static final String RECEIPT_RANGE = "H3:H";
    private static final String RECEIPT_FORMULA = """
            =LET(reportversion,"kakeibot-receipt-v1",
              MAP(A4:A,LAMBDA(tx,IF(tx="","",LET(
                link,XLOOKUP(tx,'仕訳原本'!A4:A,'仕訳原本'!H4:H,""),
                IF(LEFT(link,29)="https://discord.com/channels/",HYPERLINK(link,"画像投稿を開く"),""))))))
            """.strip();
    private static final String LEGACY_MARKER = "kakeibot-report-v1";
    private static final List<String> OLD_MARKERS = List.of(LEGACY_MARKER, "kakeibot-report-v2",
            "kakeibot-report-v3", "kakeibot-report-v4", "kakeibot-report-v5");
    private static final String MARKER = "kakeibot-report-v6";
    private static final String LEDGER = """
            txids,'仕訳原本'!A4:A,
            rawdates,'仕訳原本'!B4:B,
            parsedates,ARRAYFORMULA(IF(ISNUMBER(rawdates),INT(rawdates),IFERROR(DATEVALUE(rawdates),0))),
            dates,MAP(txids,parsedates,LAMBDA(tx,dayvalue,IF(LEFT(tx,4)="FIX-",
              XLOOKUP("TRN-"&RIGHT(tx,8),txids,parsedates,dayvalue),dayvalue))),
            debitids,'仕訳原本'!C4:C,
            creditids,'仕訳原本'!D4:D,
            amounts,'仕訳原本'!E4:E,
            fixes,ARRAYFORMULA(IFNA(FILTER(txids,LEFT(txids,4)="FIX-"),"")),
            effective,MAP(txids,LAMBDA(tx,IF(tx="",FALSE,
              IF(LEFT(tx,4)="TRN-",ISNA(MATCH("FIX-"&RIGHT(tx,8),fixes,0)),TRUE)))),
            """;
    private static final String START = """
            periodstart,IF(B1="",1,IF(ISNUMBER(B1),INT(B1),IFERROR(DATEVALUE(B1),0))),
            """;
    private static final String END = """
            periodend,IF(D1="",%s,IF(ISNUMBER(D1),INT(D1),IFERROR(DATEVALUE(D1),0))),
            """;
    private static final String BAD_PERIOD = "OR(periodstart<1,periodend<periodstart)";
    private static final String PERIOD = "ARRAYFORMULA((dates>=periodstart)*(dates<=periodend)*effective)";
    private static final List<Report> REPORTS = List.of(
            new Report(SpreadsheetLayout.JOURNAL_NAME, "A4:G", 0, 7, journal()),
            new Report("貸借対照表", "A4:D", 0, 4, assets()),
            new Report("貸借対照表", "F4:H", 5, 3, liabilities()),
            new Report("支出推移表", "A4:F", 0, 6, trend()));

    private SpreadsheetReports() {}

    private static String journal() {
        return formula("2958465", """
                postdates,ARRAYFORMULA(IF(dates>0,dates,"")),
                accounts,'科目マスタ'!A2:B,
                debitnames,ARRAYFORMULA(IFNA(VLOOKUP(debitids,accounts,2,FALSE),debitids)),
                creditnames,ARRAYFORMULA(IFNA(VLOOKUP(creditids,accounts,2,FALSE),creditids)),
                included,%s,
                IF(%s,"期間を確認",IF(SUM(included)=0,"該当なし",
                  SORT(FILTER(HSTACK(txids,postdates,debitnames,creditnames,amounts,
                    '仕訳原本'!F4:F,'仕訳原本'!G4:G),included),2,TRUE,1,TRUE))))
                """.formatted(PERIOD, BAD_PERIOD));
    }

    // At period start, include the opening but exclude transactions on that day.
    private static final String POSITION = """
            openings,ARRAYFORMULA(LEFT(txids,4)="INI-"),
            positionat,LAMBDA(acct,atstart,LET(
              signedamounts,ARRAYFORMULA(amounts*((debitids=acct)-(creditids=acct))),
              checkpoints,ARRAYFORMULA(openings*(dates>0)*(dates<=periodend)*((debitids=acct)+(creditids=acct))),
              firstday,IFNA(MIN(FILTER(dates,checkpoints)),0),
              cutoff,IF(atstart,periodstart,periodend),
              anchor,IFNA(MAX(FILTER(dates,checkpoints,dates<=cutoff)),firstday),
              initial,SUMPRODUCT(checkpoints*(dates=anchor)*signedamounts),
              initial+SUMPRODUCT(effective*(1-openings)*(dates>0)*(dates>=anchor)*
                (dates<IF(atstart,periodstart,periodend+1))*signedamounts))),
            """;

    private static String assets() {
        return formula("TODAY()", POSITION + """
                keys,IFNA(FILTER('科目マスタ'!A2:A,'科目マスタ'!C2:C="資産"),""),
                names,IFNA(FILTER('科目マスタ'!B2:B,'科目マスタ'!C2:C="資産"),""),
                balances,MAP(keys,LAMBDA(acct,IF(acct="",0,positionat(acct,FALSE)))),
                changes,MAP(keys,balances,LAMBDA(acct,closing,IF(acct="",0,closing-positionat(acct,TRUE)))),
                IF(%s,"期間を確認",
                  VSTACK(HSTACK(ARRAYFORMULA(IF(keys<>"","資産","")),names,balances,changes),
                    {"資産合計","",SUM(balances),SUM(changes)})))
                """.formatted(BAD_PERIOD));
    }

    private static String liabilities() {
        return formula("TODAY()", POSITION + """
                keys,IFNA(FILTER('科目マスタ'!A2:A,'科目マスタ'!C2:C="負債"),""),
                names,IFNA(FILTER('科目マスタ'!B2:B,'科目マスタ'!C2:C="負債"),""),
                balances,MAP(keys,LAMBDA(acct,IF(acct="",0,-positionat(acct,FALSE)))),
                assettotal,SUMIF(A4:A,"資産合計",C4:C),
                totals,{"負債合計","",SUM(balances);"純資産","",assettotal-SUM(balances);"負債・純資産合計","",assettotal},
                IF(%s,"期間を確認",
                  IF(INDEX(keys,1,1)="",totals,
                    VSTACK(HSTACK(ARRAYFORMULA(IF(keys<>"","負債","")),names,balances),totals))))
                """.formatted(BAD_PERIOD));
    }

    private static String trend() {
        return formula("2958465", """
                master,'科目マスタ'!A2:C,
                unrestricted,OR(F1="",F1="すべて"),
                withinperiod,%s,
                expenseok,ARRAYFORMULA(withinperiod*(IFNA(VLOOKUP(debitids,master,3,FALSE),"")="%s")*
                  IF(unrestricted,1,((debitids=F1)+(IFNA(VLOOKUP(debitids,master,2,FALSE),"")=F1))>0)),
                incomeok,ARRAYFORMULA(withinperiod*(IFNA(VLOOKUP(creditids,master,3,FALSE),"")="%s")*
                  IF(unrestricted,1,((creditids=F1)+(IFNA(VLOOKUP(creditids,master,2,FALSE),"")=F1))>0)),
                monthlabels,ARRAYFORMULA(TEXT(dates,"yyyy-mm")),
                IF(%s,"期間を確認",IF(SUM(expenseok)+SUM(incomeok)=0,"該当なし",LET(
                  months,UNIQUE(FILTER(monthlabels,ARRAYFORMULA(expenseok+incomeok>0))),
                  keys,VSTACK(ARRAYFORMULA(months&"|0|"),
                    ARRAYFORMULA(IF(incomeok,monthlabels&"|1|"&creditids,"")),
                    ARRAYFORMULA(IF(expenseok,monthlabels&"|2|"&debitids,"")),
                    ARRAYFORMULA(months&"|3|")),
                  linekeys,UNIQUE(FILTER(keys,keys<>"")),
                  masterorder,MAP(linekeys,LAMBDA(linekey,
                    IF(LEN(linekey)=10,0,MATCH(MID(linekey,11,80),'科目マスタ'!A2:A,0)))),
                  ordered,SORT(linekeys,ARRAYFORMULA(LEFT(linekeys,9)),TRUE,masterorder,TRUE),
                  incomevalues,MAP(ordered,LAMBDA(linekey,LET(
                    monthkey,LEFT(linekey,7),kind,MID(linekey,9,1),accountid,MID(linekey,11,80),
                    IF(kind="0",0,SUMPRODUCT((monthlabels=monthkey)*incomeok*amounts*
                      IF(kind="3",1,creditids=accountid)))))),
                  expensevalues,MAP(ordered,LAMBDA(linekey,LET(
                    monthkey,LEFT(linekey,7),kind,MID(linekey,9,1),accountid,MID(linekey,11,80),
                    IF(kind="0",0,SUMPRODUCT((monthlabels=monthkey)*expenseok*amounts*
                      IF(kind="3",1,debitids=accountid)))))),
                  MAKEARRAY(ROWS(ordered),6,LAMBDA(rowindex,colindex,LET(
                    linekey,INDEX(ordered,rowindex,1),kind,MID(linekey,9,1),accountid,MID(linekey,11,80),
                    incomevalue,INDEX(incomevalues,rowindex,1),expensevalue,INDEX(expensevalues,rowindex,1),
                    SWITCH(colindex,1,LEFT(linekey,7),2,SWITCH(kind,"0","月","3","合計","明細"),
                      3,IF(OR(kind="1",kind="2"),IFNA(VLOOKUP(accountid,master,2,FALSE),accountid),""),
                      4,IF(kind="0","",incomevalue),5,IF(kind="0","",expensevalue),
                      6,IF(kind="0","",incomevalue-expensevalue)))))))))
                """.formatted(PERIOD, Classification.EXPENSE.label(), Classification.REVENUE.label(), BAD_PERIOD));
    }

    private static String formula(String defaultEnd, String body) {
        return ("=LET(reportversion,\"" + MARKER + "\"," + LEDGER + START + END.formatted(defaultEnd) + body)
                .lines().map(String::strip).collect(Collectors.joining());
    }

    static List<String> ranges(Map<String, Tab> tabs) throws IOException {
        for (Report report : REPORTS) {
            if (!tabs.containsKey(report.title())) {
                throw new IOException("「" + report.title() + "」が見つかりませんでした。");
            }
        }
        var ranges = new ArrayList<>(REPORTS.stream().map(report -> "'" + report.title() + "'!"
                + report.existingRange(tabs.get(report.title()))).toList());
        Tab journal = tabs.get(SpreadsheetLayout.JOURNAL_NAME);
        ranges.add("'" + SpreadsheetLayout.JOURNAL_NAME + "'!" + (journal.rows() >= 4 && journal.columns() >= 9
                ? "I4" : "A1"));
        Tab ledger = tabs.get(LEDGER_TITLE);
        ranges.add("'" + (ledger == null ? SpreadsheetLayout.JOURNAL_NAME : LEDGER_TITLE) + "'!A1");
        ranges.add(receiptRange(SpreadsheetLayout.JOURNAL_NAME, journal));
        ranges.add(ledger == null ? "'" + SpreadsheetLayout.JOURNAL_NAME + "'!A1" : receiptRange(LEDGER_TITLE, ledger));
        return ranges;
    }

    private static String receiptRange(String title, Tab tab) {
        return "'" + title + "'!" + (tab.columns() >= 8 && tab.rows() >= 3 ? RECEIPT_RANGE : "A1");
    }

    static DataArray requests(Map<String, Tab> tabs, DataArray responses, int rowCapacity, String editor)
            throws IOException {
        if (responses.length() != REPORTS.size() + 4) {
            throw new IOException("帳票の表示範囲を確認できませんでした。");
        }
        DataArray requests = DataArray.empty();
        boolean migration = !tabs.containsKey(LEDGER_TITLE);
        if (migration) {
            migrateLedger(tabs, rows(responses, 0), rowCapacity, editor, requests);
        } else if (!LEDGER_MARKER.equals(firstValue(rows(responses, REPORTS.size() + 1)))) {
            throw new Conflict(LEDGER_TITLE, "A1");
        }
        if (managed(firstValue(rows(responses, REPORTS.size())), LEGACY_MARKER)) {
            int journalId = tabs.get(SpreadsheetLayout.JOURNAL_NAME).id();
            requests.add(clearValues(journalId, 3, 4, 8, 9));
        }
        var extended = new HashSet<Integer>();
        for (int index = 0; index < REPORTS.size(); index++) {
            Report report = REPORTS.get(index);
            Tab tab = tabs.get(report.title());
            if (tab == null) {
                throw new IOException("「" + report.title() + "」が見つかりませんでした。");
            }
            DataArray values = report.hasExistingRange(tab) ? rows(responses, index) : DataArray.empty();
            if (tab.rows() < rowCapacity && extended.add(tab.id())) {
                requests.add(DataObject.empty().put("appendDimension", DataObject.empty()
                        .put("sheetId", tab.id()).put("dimension", "ROWS").put("length", rowCapacity - tab.rows())));
            }
            String first = firstValue(values);
            if (managed(first, MARKER)) {
                continue;
            }
            if (!(index == 0 && migration) && OLD_MARKERS.stream().noneMatch(marker -> managed(first, marker))
                    && !values.stream(DataArray::getArray).allMatch(row -> row.toList().stream().allMatch(""::equals))) {
                throw new Conflict(report.title(), report.range());
            }
            if (tab.columns() < report.startColumn() + report.width()) {
                int missing = report.startColumn() + report.width() - tab.columns();
                requests.add(DataObject.empty().put("appendDimension", DataObject.empty()
                        .put("sheetId", tab.id()).put("dimension", "COLUMNS").put("length", missing)));
            }
            requests.add(anchor(tab.id(), report));
            if (index == 0) {
                SpreadsheetStyle.applyDateColumn(requests, tab.id());
            }
        }
        if (!migration) {
            prepareReceiptColumn(tabs.get(LEDGER_TITLE), LEDGER_TITLE, rows(responses, REPORTS.size() + 3), requests);
        }
        prepareReceiptColumn(tabs.get(SpreadsheetLayout.JOURNAL_NAME), SpreadsheetLayout.JOURNAL_NAME,
                rows(responses, REPORTS.size() + 2), requests);
        return requests;
    }

    private static void prepareReceiptColumn(Tab tab, String title, DataArray existing, DataArray requests)
            throws Conflict {
        boolean ledger = LEDGER_TITLE.equals(title);
        if (tab.columns() < 8 || tab.rows() < 3) {
            existing = DataArray.empty();
        }
        Object header = cellValue(existing, 0);
        if (!header.equals("") && !SpreadsheetLayout.RECEIPT_HEADER.equals(header)) {
            throw new Conflict(title, RECEIPT_RANGE);
        }
        if (ledger && SpreadsheetLayout.RECEIPT_HEADER.equals(header)) {
            return;
        }
        if (!ledger && cellValue(existing, 1) instanceof String formula && managed(formula, RECEIPT_MARKER)) {
            if (header.equals("")) {
                requests.add(writeCell(tab.id(), 2, 7, "stringValue", SpreadsheetLayout.RECEIPT_HEADER));
            }
            return;
        }
        for (int index = 1; index < existing.length(); index++) {
            if (!existing.getArray(index).toList().stream().allMatch(""::equals)) {
                throw new Conflict(title, RECEIPT_RANGE);
            }
        }
        if (tab.columns() < 8) {
            requests.add(DataObject.empty().put("appendDimension", DataObject.empty()
                    .put("sheetId", tab.id()).put("dimension", "COLUMNS").put("length", 8 - tab.columns())));
        }
        if (header.equals("")) {
            requests.add(writeCell(tab.id(), 2, 7, "stringValue", SpreadsheetLayout.RECEIPT_HEADER));
        }
        if (!ledger) {
            requests.add(writeCell(tab.id(), 3, 7, "formulaValue", RECEIPT_FORMULA));
            SpreadsheetStyle.applyReceiptColumn(requests, tab.id());
        }
    }

    private static void migrateLedger(Map<String, Tab> tabs, DataArray values, int rowCapacity, String editor,
                                      DataArray requests) throws IOException {
        Tab journal = tabs.get(SpreadsheetLayout.JOURNAL_NAME);
        // Collect and validate existing journal records before moving the whole value range in one atomic batch.
        if (journal.rows() >= 4) {
            DataArray journalRows = DataArray.empty().add(DataArray.fromCollection(SpreadsheetLayout.JOURNAL_HEADERS));
            values.stream(DataArray::getArray).forEach(journalRows::add);
            JournalRows.read(journalRows);
        }
        Set<Integer> ids = tabs.values().stream().map(Tab::id).collect(Collectors.toSet());
        int ledgerId = 1;
        while (ids.contains(ledgerId)) {
            ledgerId++;
        }
        int end = 3 + values.length();
        SpreadsheetInitializer.addHiddenLedger(requests, ledgerId, Math.max(rowCapacity, end), editor);
        if (!values.isEmpty() && journal.rows() >= 4) {
            requests.add(DataObject.empty().put("copyPaste", DataObject.empty()
                    .put("source", grid(journal.id(), 3, end, 0, 7))
                    .put("destination", grid(ledgerId, 3, end, 0, 7))
                    .put("pasteType", "PASTE_VALUES").put("pasteOrientation", "NORMAL")));
            requests.add(clearValues(journal.id(), 3, end, 0, 7));
        }
    }

    private static DataObject clearValues(int id, int row, int endRow, int column, int endColumn) {
        return DataObject.empty().put("updateCells", DataObject.empty()
                .put("range", grid(id, row, endRow, column, endColumn))
                .put("rows", DataArray.empty()).put("fields", "userEnteredValue"));
    }

    static DataObject grid(int id, int row, int endRow, int column, int endColumn) {
        return DataObject.empty().put("sheetId", id).put("startRowIndex", row).put("endRowIndex", endRow)
                .put("startColumnIndex", column).put("endColumnIndex", endColumn);
    }

    private static DataArray rows(DataArray responses, int index) {
        return responses.getObject(index).optArray("values").orElseGet(DataArray::empty);
    }

    private static String firstValue(DataArray values) {
        return cellValue(values, 0) instanceof String text ? text : "";
    }

    private static Object cellValue(DataArray values, int row) {
        return values.length() <= row || values.getArray(row).isEmpty() ? ""
                : values.getArray(row).toList().getFirst();
    }

    private static boolean managed(String formula, String marker) {
        String prefix = "=LET(reportversion,\"" + marker + "\",";
        return formula.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    static int rowCapacity(int entries) {
        return Math.max(1000, ((4 * entries + 1015) / 1000) * 1000);
    }

    static List<String> anchors() {
        var anchors = new ArrayList<>(REPORTS.stream()
                .map(report -> "'" + report.title() + "'!" + (char) ('A' + report.startColumn()) + "4").toList());
        anchors.add("'" + SpreadsheetLayout.JOURNAL_NAME + "'!H4");
        return anchors;
    }

    static void checkErrors(DataArray sheets) throws IOException {
        for (int index = 0; index < sheets.length(); index++) {
            DataObject sheet = sheets.getObject(index);
            String title = sheet.getObject("properties").getString("title");
            DataArray cells = sheet.optArray("data").orElseGet(DataArray::empty);
            for (int cellIndex = 0; cellIndex < cells.length(); cellIndex++) {
                DataArray rows = cells.getObject(cellIndex).optArray("rowData").orElseGet(DataArray::empty);
                if (rows.isEmpty()) {
                    continue;
                }
                DataArray values = rows.getObject(0).optArray("values").orElseGet(DataArray::empty);
                if (!values.isEmpty() && values.getObject(0).optObject("effectiveValue")
                        .flatMap(value -> value.optObject("errorValue")).isPresent()) {
                    throw new JournalStore.ReportConflict("「" + title + "」に帳票数式のエラーがあります。シートを確認してください。");
                }
            }
        }
    }

    private static DataObject anchor(int sheetId, Report report) {
        return writeCell(sheetId, 3, report.startColumn(), "formulaValue", report.formula());
    }

    private static DataObject writeCell(int sheetId, int rowIndex, int columnIndex, String field, String value) {
        DataObject cell = DataObject.empty().put("userEnteredValue", DataObject.empty().put(field, value));
        DataObject row = DataObject.empty().put("values", DataArray.empty().add(cell));
        return DataObject.empty().put("updateCells", DataObject.empty()
                .put("start", DataObject.empty().put("sheetId", sheetId).put("rowIndex", rowIndex)
                        .put("columnIndex", columnIndex))
                .put("rows", DataArray.empty().add(row)).put("fields", "userEnteredValue"));
    }

    record Tab(int id, int rows, int columns) {}

    private record Report(String title, String range, int startColumn, int width, String formula) {
        boolean hasExistingRange(Tab tab) {
            return tab.rows() >= 4 && tab.columns() > startColumn;
        }

        String existingRange(Tab tab) {
            if (!hasExistingRange(tab)) {
                return "A1";
            }
            char first = (char) ('A' + startColumn);
            char last = (char) ('A' + Math.min(startColumn + width, tab.columns()) - 1);
            return first + "4:" + last;
        }
    }

    static final class Conflict extends IOException {
        Conflict(String title, String range) {
            super("「" + title + "」の " + range + " に既存のデータがあるため、帳票を準備できませんでした。");
        }
    }
}
