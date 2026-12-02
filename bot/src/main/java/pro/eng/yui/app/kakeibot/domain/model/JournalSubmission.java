package pro.eng.yui.app.kakeibot.domain.model;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Kind;

public record JournalSubmission(UUID operationId, Type type, LocalDate date, long amount, String category,
                                String from, String to, String counterparty, String memo) {
    public static final long MAX_AMOUNT = 999_999_999_999_999L;

    public JournalSubmission {
        if (amount < 1 || amount > MAX_AMOUNT) {
            throw new IllegalArgumentException("金額は1円以上15桁以内の整数で指定してください。");
        }
        if (date != null && (date.getYear() < 2000 || date.getYear() > 2099)) {
            throw new IllegalArgumentException("取引日は2000年から2099年の範囲で指定してください。");
        }
        if (category.length() > 80 || from.length() > 80 || to.length() > 80
                || counterparty.length() > 200 || memo.length() > 1000) {
            throw new IllegalArgumentException("科目ID・相手先・メモの文字数を確認してください。");
        }
        if (type == Type.OUT && !to.isEmpty() || type == Type.IN && !from.isEmpty()
                || type == Type.MOVE && (!category.isEmpty() || !counterparty.isEmpty())) {
            throw new IllegalArgumentException("取引種別に対応する項目を指定してください。");
        }
    }

    public JournalEntry entry(String id, LocalDate effectiveDate, List<MasterAccount> accounts, String source) {
        String debit = switch (type) {
            case OUT -> account(accounts, category, kind -> kind == Kind.EXPENSE, "費目");
            case IN -> account(accounts, to, kind -> kind == Kind.CASH || kind == Kind.DEPOSIT, "入金先");
            case MOVE -> account(accounts, to, Kind::isAccount, "払込み先");
        };
        String credit = switch (type) {
            case OUT -> account(accounts, from, kind -> kind == Kind.CASH || kind == Kind.DEPOSIT
                    || kind == Kind.CARD, "支払元");
            case IN -> account(accounts, category, kind -> kind == Kind.INCOME, "収入科目");
            case MOVE -> account(accounts, from, Kind::isAccount, "引出し元");
        };
        if (debit.equals(credit)) {
            throw new IllegalArgumentException("引出し元と払込み先は異なる科目を指定してください。");
        }
        String detail = counterparty.isEmpty() ? memo
                : "相手先 " + counterparty + (memo.isEmpty() ? "" : "\n" + memo);
        return new JournalEntry(id, effectiveDate, debit, credit, amount, detail, source);
    }

    private static String account(List<MasterAccount> accounts, String id, Predicate<Kind> allowed, String label) {
        return accounts.stream().filter(entry -> entry.id().equals(id) && entry.enabled() && allowed.test(entry.kind()))
                .findFirst().map(MasterAccount::id)
                .orElseThrow(() -> new IllegalArgumentException(label + "に利用できる科目を指定してください。"));
    }

    public enum Type { OUT, IN, MOVE }
}
