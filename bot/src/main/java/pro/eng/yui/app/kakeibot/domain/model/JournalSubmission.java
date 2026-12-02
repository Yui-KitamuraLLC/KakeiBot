package pro.eng.yui.app.kakeibot.domain.model;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Kind;

public record JournalSubmission(UUID operationId, Type type, LocalDate date, long amount, String category,
                                String from, String to, String counterparty, String memo, String receiptUrl) {
    public static final long MAX_AMOUNT = 999_999_999_999_999L;
    public static final String OPENING_EQUITY = "開始残高繰越";

    public JournalSubmission(UUID operationId, Type type, LocalDate date, long amount, String category,
                             String from, String to, String counterparty, String memo) {
        this(operationId, type, date, amount, category, from, to, counterparty, memo, "");
    }

    public JournalSubmission {
        if (type == Type.OPENING && date == null) {
            throw new IllegalArgumentException("開始残高の基準日を指定してください。");
        }
        if (type == Type.OPENING && (amount < 0 || amount > MAX_AMOUNT)) {
            throw new IllegalArgumentException("開始残高は0円以上15桁以内の整数で指定してください。");
        }
        if (type != Type.OPENING && (amount < 1 || amount > MAX_AMOUNT)) {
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
                || type == Type.MOVE && (!category.isEmpty() || !counterparty.isEmpty())
                || type == Type.OPENING && (!category.isEmpty() || !counterparty.isEmpty() || !from.isEmpty())) {
            throw new IllegalArgumentException("取引種別に対応する項目を指定してください。");
        }
    }

    public JournalEntry entry(String id, LocalDate effectiveDate, List<MasterAccount> accounts, String source) {
        return resolve(accounts).entry(id, effectiveDate, source);
    }

    public Posting resolve(List<MasterAccount> accounts) {
        String debit;
        String credit;
        switch (type) {
            case OUT -> {
                debit = account(accounts, category, kind -> kind == Kind.EXPENSE, "費目").id();
                credit = account(accounts, from, kind -> kind == Kind.CASH || kind == Kind.DEPOSIT
                        || kind == Kind.CARD, "支払元").id();
            }
            case IN -> {
                debit = account(accounts, to, kind -> kind == Kind.CASH || kind == Kind.DEPOSIT, "入金先").id();
                credit = account(accounts, category, kind -> kind == Kind.INCOME, "収入科目").id();
            }
            case MOVE -> {
                debit = account(accounts, to, Kind::isAccount, "払込み先").id();
                credit = account(accounts, from, Kind::isAccount, "引出し元").id();
            }
            case OPENING -> {
                MasterAccount account = account(accounts, to, Kind::isAccount, "開始残高の対象口座");
                boolean asset = account.kind().classification() == MasterAccount.Classification.ASSET;
                debit = asset ? account.id() : OPENING_EQUITY;
                credit = asset ? OPENING_EQUITY : account.id();
            }
            default -> throw new IllegalStateException("Unknown journal type");
        }
        if (debit.equals(credit)) {
            throw new IllegalArgumentException("引出し元と払込み先は異なる科目を指定してください。");
        }
        String detail = counterparty.isEmpty() ? memo
                : "相手先 " + counterparty + (memo.isEmpty() ? "" : "\n" + memo);
        return new Posting(debit, credit, amount, detail, receiptUrl);
    }

    private static MasterAccount account(List<MasterAccount> accounts, String id, Predicate<Kind> allowed,
                                         String label) {
        return accounts.stream().filter(entry -> entry.id().equals(id) && entry.enabled() && allowed.test(entry.kind()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(label + "に利用できる科目を指定してください。"));
    }

    public enum Type {
        OUT, IN, MOVE, OPENING
    }

    public record Posting(String debit, String credit, long amount, String memo, String receiptUrl) {
        public JournalEntry entry(String id, LocalDate date, String source) {
            return new JournalEntry(id, date, debit, credit, amount, memo, source, receiptUrl);
        }
    }
}
