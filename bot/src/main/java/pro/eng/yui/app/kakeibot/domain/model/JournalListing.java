package pro.eng.yui.app.kakeibot.domain.model;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public record JournalListing(String category, List<Line> lines) {
    public static JournalListing select(Map<String, JournalEntry> entries, List<MasterAccount> accounts,
                                        LocalDate start, LocalDate end, String category) {
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("開始日は終了日以前を指定してください。");
        }
        String accountId = category.isEmpty() ? "" : categoryId(accounts, category);
        var names = accounts.stream().collect(Collectors.toMap(MasterAccount::id, MasterAccount::name));
        var lines = JournalEntry.effective(entries)
                .filter(entry -> !entry.date().isBefore(start) && !entry.date().isAfter(end))
                .filter(entry -> accountId.isEmpty() || accountId.equals(entry.debit()) || accountId.equals(entry.credit()))
                .map(entry -> new Line(transactionId(entries, entry.id()), entry.date(),
                        names.getOrDefault(entry.debit(), entry.debit()), names.getOrDefault(entry.credit(), entry.credit()),
                        entry.amount(), entry.memo(), entry.source(), !entry.receiptUrl().isEmpty()))
                .sorted(Comparator.comparing(Line::date).thenComparing(Line::id)).toList();
        return new JournalListing(names.getOrDefault(accountId, accountId), lines);
    }

    private static String categoryId(List<MasterAccount> accounts, String category) {
        if (JournalSubmission.OPENING_EQUITY.equals(category)
                || accounts.stream().anyMatch(account -> account.id().equals(category))) {
            return category;
        }
        var matches = accounts.stream().filter(account -> account.name().equals(category)).toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException(matches.isEmpty() ? "指定した科目が見つかりません。科目名または科目IDを確認してください。"
                    : "同名の科目が複数あります。科目IDで指定してください。");
        }
        return matches.getFirst().id();
    }

    private static String transactionId(Map<String, JournalEntry> entries, String id) {
        if (id.startsWith("FIX-")) {
            String original = "TRN-" + id.substring(4);
            if (entries.containsKey(original)) {
                return original;
            }
        }
        return id;
    }

    public record Line(String id, LocalDate date, String debit, String credit, long amount, String memo,
                       String source, boolean hasReceipt) {}
}
