package pro.eng.yui.app.kakeibot.domain.model;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.math.BigInteger.ZERO;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification.ASSET;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification.EXPENSE;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Classification.REVENUE;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Kind.CASH;
import static pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Kind.DEPOSIT;

public record JournalReport(List<Month> months, List<Balance> balances, BigInteger cashToday) {
    public static JournalReport summarize(Map<String, JournalEntry> entries, List<MasterAccount> accounts,
                                          LocalDate start, LocalDate end, LocalDate today) {
        Map<String, MasterAccount> master = accounts.stream()
                .collect(Collectors.toMap(MasterAccount::id, Function.identity()));
        Map<YearMonth, Map<MasterAccount, BigInteger>> months = new TreeMap<>();
        Map<String, BigInteger> balances = new LinkedHashMap<>();
        Map<String, BigInteger> baseline = new LinkedHashMap<>();
        Map<String, BigInteger> current = new LinkedHashMap<>();
        var opened = new HashSet<String>();
        // A dated balance is the opening amount before that day's transactions.
        JournalEntry.effective(entries).sorted(Comparator.comparing(JournalEntry::date)
                .thenComparing(entry -> !entry.id().startsWith("INI-"))).forEach(entry -> {
            BigInteger amount = BigInteger.valueOf(entry.amount());
            if (entry.id().startsWith("INI-")) {
                boolean debit = master.containsKey(entry.debit());
                String account = debit ? entry.debit() : entry.credit();
                BigInteger value = debit ? amount : amount.negate();
                if (!entry.date().isAfter(today)) {
                    current.put(account, value);
                }
                if (!entry.date().isAfter(end)) {
                    balances.put(account, value);
                    if (opened.add(account) || !entry.date().isAfter(start)) {
                        baseline.put(account, value);
                    }
                }
                return;
            }
            if (!entry.date().isAfter(today)) {
                post(current, entry, amount);
            }
            if (entry.date().isAfter(end)) {
                return;
            }
            post(balances, entry, amount);
            if (entry.date().isBefore(start)) {
                post(baseline, entry, amount);
                return;
            }
            addMovement(months, entry.date(), master.get(entry.debit()), EXPENSE, amount);
            addMovement(months, entry.date(), master.get(entry.credit()), REVENUE, amount);
        });
        List<MasterAccount> trendOrder = Stream.concat(
                accounts.stream().filter(account -> account.kind().classification() == REVENUE),
                accounts.stream().filter(account -> account.kind().classification() == EXPENSE)).toList();
        List<Month> trend = months.entrySet().stream()
                .map(month -> new Month(month.getKey(), trendOrder.stream()
                        .filter(month.getValue()::containsKey)
                        .map(account -> new Movement(account, month.getValue().get(account))).toList()))
                .toList();
        List<Balance> position = accounts.stream().filter(account -> account.kind().isAccount())
                .map(account -> {
                    BigInteger balance = balances.getOrDefault(account.id(), ZERO);
                    BigInteger change = balance.subtract(baseline.getOrDefault(account.id(), ZERO));
                    return account.kind().classification() == ASSET
                            ? new Balance(account, balance, change)
                            : new Balance(account, balance.negate(), change.negate());
                }).toList();
        BigInteger cash = accounts.stream().filter(account -> account.kind() == CASH || account.kind() == DEPOSIT)
                .map(account -> current.getOrDefault(account.id(), ZERO)).reduce(ZERO, BigInteger::add);
        return new JournalReport(trend, position, cash);
    }

    private static void post(Map<String, BigInteger> balances, JournalEntry entry, BigInteger amount) {
        balances.merge(entry.debit(), amount, BigInteger::add);
        balances.merge(entry.credit(), amount.negate(), BigInteger::add);
    }

    private static void addMovement(Map<YearMonth, Map<MasterAccount, BigInteger>> months, LocalDate date,
                                    MasterAccount account, MasterAccount.Classification kind, BigInteger amount) {
        if (account != null && account.kind().classification() == kind) {
            months.computeIfAbsent(YearMonth.from(date), month -> new LinkedHashMap<>())
                    .merge(account, amount, BigInteger::add);
        }
    }

    public record Balance(MasterAccount account, BigInteger amount, BigInteger change) {}

    public record Movement(MasterAccount account, BigInteger amount) {}

    public record Month(YearMonth month, List<Movement> movements) {
        public BigInteger total(MasterAccount.Classification kind) {
            return movements.stream().filter(item -> item.account().kind().classification() == kind)
                    .map(Movement::amount).reduce(ZERO, BigInteger::add);
        }
    }
}
