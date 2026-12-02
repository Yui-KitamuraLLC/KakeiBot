package pro.eng.yui.app.kakeibot.domain.model;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification;

public record JournalSpending(BigInteger total, List<Line> lines) {
    public static JournalSpending sum(Map<String, JournalEntry> entries, List<MasterAccount> accounts,
                                     LocalDate start, LocalDate end) {
        Map<String, MasterAccount> expenses = accounts.stream()
                .filter(account -> account.kind().classification() == Classification.EXPENSE)
                .collect(Collectors.toMap(MasterAccount::id, Function.identity()));
        Map<String, BigInteger> totals = new HashMap<>();
        JournalEntry.effective(entries)
                .filter(entry -> expenses.containsKey(entry.debit()))
                .filter(entry -> !entry.date().isBefore(start) && !entry.date().isAfter(end))
                .forEach(entry -> totals.merge(entry.debit(), BigInteger.valueOf(entry.amount()), BigInteger::add));
        var lines = totals.entrySet().stream()
                .map(line -> new Line(line.getKey(), expenses.get(line.getKey()).name(), line.getValue()))
                .sorted(Comparator.comparing(Line::amount).reversed().thenComparing(Line::name).thenComparing(Line::id))
                .toList();
        BigInteger total = lines.stream().map(Line::amount).reduce(BigInteger.ZERO, BigInteger::add);
        return new JournalSpending(total, lines);
    }

    public record Line(String id, String name, BigInteger amount) {}
}
