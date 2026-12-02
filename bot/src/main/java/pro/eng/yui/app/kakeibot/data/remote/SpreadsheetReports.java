package pro.eng.yui.app.kakeibot.data.remote;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

final class SpreadsheetReports {
    private static final String MARKER = "kakeibot-report-v1";
    private static final String LEDGER = """
            ledger,IFNA(FILTER('仕訳帳'!A4:G,'仕訳帳'!A4:A<>""),{"",0,"","",0,"",""}),
            txids,CHOOSECOLS(ledger,1),
            rawdates,CHOOSECOLS(ledger,2),
            dates,ARRAYFORMULA(IF(ISNUMBER(rawdates),INT(rawdates),IFERROR(DATEVALUE(rawdates),0))),
            debitids,CHOOSECOLS(ledger,3),
            creditids,CHOOSECOLS(ledger,4),
            amounts,CHOOSECOLS(ledger,5),
            fixes,IFNA(FILTER(txids,ARRAYFORMULA(LEFT(txids,4)="FIX-")),""),
            effective,MAP(txids,LAMBDA(tx,IF(LEFT(tx,4)="TRN-",ISNA(MATCH("FIX-"&RIGHT(tx,8),fixes,0)),TRUE))),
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
            new Report("仕訳帳", "I4:O", 8, 7, journal()),
            new Report("貸借対照表", "A4:D", 0, 4, assets()),
            new Report("貸借対照表", "F4:H", 5, 3, liabilities()),
            new Report("支出推移表", "A4:F", 0, 6, trend()));

    private SpreadsheetReports() {}

    private static String journal() {
        return formula("2958465", """
                header,{"取引ID","取引日","借方科目","貸方科目","金額","メモ","入力元"},
                postdates,ARRAYFORMULA(IF(dates>0,TEXT(dates,"yyyy-mm-dd"),"")),
                accounts,'科目マスタ'!A2:B,
                debitnames,ARRAYFORMULA(IFNA(VLOOKUP(debitids,accounts,2,FALSE),debitids)),
                creditnames,ARRAYFORMULA(IFNA(VLOOKUP(creditids,accounts,2,FALSE),creditids)),
                display,HSTACK(txids,postdates,debitnames,creditnames,amounts,CHOOSECOLS(ledger,6,7)),
                IF(%s,VSTACK(header,{"期間を確認","","","","","",""}),
                  VSTACK(header,IFNA(SORT(FILTER(display,%s),2,TRUE,1,TRUE),{"該当なし","","","","","",""}))))
                """.formatted(BAD_PERIOD, PERIOD));
    }

    private static String assets() {
        return formula("TODAY()", """
                accounts,IFNA(FILTER('科目マスタ'!A2:B,'科目マスタ'!C2:C="資産"),{"",""}),
                keys,CHOOSECOLS(accounts,1),names,CHOOSECOLS(accounts,2),
                balances,MAP(keys,LAMBDA(acct,IF(acct="",0,
                  SUMPRODUCT((dates>0)*(dates<=periodend)*effective*amounts*((debitids=acct)-(creditids=acct)))))),
                changes,MAP(keys,LAMBDA(acct,IF(acct="",0,
                  SUMPRODUCT(%s*amounts*((debitids=acct)-(creditids=acct)))))),
                IF(%s,"期間を確認",
                  VSTACK(HSTACK(ARRAYFORMULA(IF(keys<>"","資産","")),names,balances,changes),
                    {"資産合計","",SUM(balances),SUM(changes)})))
                """.formatted(PERIOD, BAD_PERIOD));
    }

    private static String liabilities() {
        return formula("TODAY()", """
                accounts,IFNA(FILTER('科目マスタ'!A2:B,'科目マスタ'!C2:C="負債"),{"",""}),
                keys,CHOOSECOLS(accounts,1),names,CHOOSECOLS(accounts,2),
                balances,MAP(keys,LAMBDA(acct,IF(acct="",0,
                  SUMPRODUCT((dates>0)*(dates<=periodend)*effective*amounts*((creditids=acct)-(debitids=acct)))))),
                assettotal,SUMIF(A4:A,"資産合計",C4:C),
                IF(%s,"期間を確認",
                  VSTACK(IFNA(FILTER(HSTACK(ARRAYFORMULA(IF(keys<>"","負債","")),names,balances),keys<>""),{"","",""}),
                    {"負債合計","",SUM(balances);"純資産","",assettotal-SUM(balances);"負債・純資産合計","",assettotal})))
                """.formatted(BAD_PERIOD));
    }

    private static String trend() {
        return formula("2958465", """
                master,'科目マスタ'!A2:C,
                expenses,ARRAYFORMULA(IF(IFNA(VLOOKUP(debitids,master,3,FALSE),"")="費用",debitids,"")),
                incomes,ARRAYFORMULA(IF(IFNA(VLOOKUP(creditids,master,3,FALSE),"")="収益",creditids,"")),
                statistic,VSTACK(expenses,incomes),
                labels,ARRAYFORMULA(IFNA(VLOOKUP(statistic,master,2,FALSE),"")),
                monthlabels,ARRAYFORMULA(TEXT(dates,"yyyy-mm")),
                zeroes,ARRAYFORMULA(0*amounts),
                selected,ARRAYFORMULA(IF(OR(F1="",F1="すべて"),statistic<>"",((statistic=F1)+(labels=F1))>0)),
                valid,VSTACK(%s,%s),
                IF(%s,"期間を確認",IFNA(LET(
                  chosen,FILTER(HSTACK(VSTACK(monthlabels,monthlabels),statistic,VSTACK(zeroes,amounts),
                    VSTACK(amounts,zeroes)),(statistic<>"")*selected*valid),
                  allgroups,QUERY(chosen,"select Col1,Col2,sum(Col3),sum(Col4) group by Col1,Col2 label sum(Col3) '',sum(Col4) ''",0),
                  groups,FILTER(allgroups,ARRAYFORMULA(REGEXMATCH(TO_TEXT(CHOOSECOLS(allgroups,1)),"^[0-9]{4}-[0-9]{2}$"))),
                  allmonths,QUERY(chosen,"select Col1,sum(Col3),sum(Col4) group by Col1 label sum(Col3) '',sum(Col4) ''",0),
                  months,FILTER(allmonths,ARRAYFORMULA(REGEXMATCH(TO_TEXT(CHOOSECOLS(allmonths,1)),"^[0-9]{4}-[0-9]{2}$"))),
                  groupnames,ARRAYFORMULA(IFNA(VLOOKUP(CHOOSECOLS(groups,2),master,2,FALSE),CHOOSECOLS(groups,2))),
                  details,HSTACK(CHOOSECOLS(groups,1),ARRAYFORMULA(IF(CHOOSECOLS(groups,1)<>"",1,0)),
                    ARRAYFORMULA(IF(CHOOSECOLS(groups,1)<>"","明細","")),groupnames,CHOOSECOLS(groups,3,4),
                    ARRAYFORMULA(CHOOSECOLS(groups,3)-CHOOSECOLS(groups,4))),
                  monthname,CHOOSECOLS(months,1),
                  blankcols,MAKEARRAY(ROWS(months),4,LAMBDA(rowindex,colindex,"")),
                  headings,HSTACK(monthname,ARRAYFORMULA(IF(monthname<>"",0,0)),ARRAYFORMULA(IF(monthname<>"","月","")),blankcols),
                  totals,HSTACK(monthname,ARRAYFORMULA(IF(monthname<>"",2,0)),ARRAYFORMULA(IF(monthname<>"","合計","")),
                    MAKEARRAY(ROWS(months),1,LAMBDA(rowindex,colindex,"")),CHOOSECOLS(months,2,3),
                    ARRAYFORMULA(CHOOSECOLS(months,2)-CHOOSECOLS(months,3))),
                  CHOOSECOLS(SORT(VSTACK(headings,details,totals),1,TRUE,2,TRUE,4,TRUE),1,3,4,5,6,7)),"該当なし")))
                """.formatted(PERIOD, PERIOD, BAD_PERIOD));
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
        return REPORTS.stream().map(report -> "'" + report.title() + "'!"
                + report.existingRange(tabs.get(report.title()))).toList();
    }

    static DataArray requests(Map<String, Tab> tabs, DataArray responses) throws IOException {
        return requests(tabs, responses, 1000);
    }

    static DataArray requests(Map<String, Tab> tabs, DataArray responses, int rowCapacity) throws IOException {
        if (responses.length() != REPORTS.size()) {
            throw new IOException("帳票の表示範囲を確認できませんでした。");
        }
        DataArray requests = DataArray.empty();
        var extended = new HashSet<Integer>();
        for (int index = 0; index < REPORTS.size(); index++) {
            Report report = REPORTS.get(index);
            Tab tab = tabs.get(report.title());
            if (tab == null) {
                throw new IOException("「" + report.title() + "」が見つかりませんでした。");
            }
            DataArray values = report.hasExistingRange(tab)
                    ? responses.getObject(index).optArray("values").orElseGet(DataArray::empty) : DataArray.empty();
            if (tab.rows() < rowCapacity && extended.add(tab.id())) {
                requests.add(DataObject.empty().put("appendDimension", DataObject.empty()
                        .put("sheetId", tab.id()).put("dimension", "ROWS").put("length", rowCapacity - tab.rows())));
            }
            if (isManaged(values)) {
                continue;
            }
            if (!values.stream(DataArray::getArray).allMatch(row -> row.toList().stream().allMatch(""::equals))) {
                throw new Conflict(report.title(), report.range());
            }
            if (tab.columns() < report.startColumn() + report.width()) {
                int missing = report.startColumn() + report.width() - tab.columns();
                requests.add(DataObject.empty().put("appendDimension", DataObject.empty()
                        .put("sheetId", tab.id()).put("dimension", "COLUMNS").put("length", missing)));
            }
            requests.add(anchor(tab.id(), report));
        }
        return requests;
    }

    static int rowCapacity(int entries) {
        return Math.max(1000, ((4 * entries + 1015) / 1000) * 1000);
    }

    static List<String> anchors() {
        return REPORTS.stream().map(report -> "'" + report.title() + "'!" + (char) ('A' + report.startColumn()) + "4")
                .toList();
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

    private static boolean isManaged(DataArray values) {
        if (values.isEmpty() || values.getArray(0).isEmpty()) {
            return false;
        }
        String first = values.getArray(0).getString(0, "");
        return first.startsWith("=") && first.contains(MARKER);
    }

    private static DataObject anchor(int sheetId, Report report) {
        DataObject cell = DataObject.empty().put("userEnteredValue",
                DataObject.empty().put("formulaValue", report.formula()));
        DataObject row = DataObject.empty().put("values", DataArray.empty().add(cell));
        return DataObject.empty().put("updateCells", DataObject.empty()
                .put("start", DataObject.empty().put("sheetId", sheetId).put("rowIndex", 3)
                        .put("columnIndex", report.startColumn()))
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
