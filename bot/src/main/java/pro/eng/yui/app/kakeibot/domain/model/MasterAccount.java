package pro.eng.yui.app.kakeibot.domain.model;

import java.util.Arrays;
import java.util.List;

public record MasterAccount(String id, String name, Kind kind, boolean enabled) {
    public static final MasterAccount CASH = new MasterAccount("CASH", "現金", Kind.CASH, true);

    public static final List<MasterAccount> PRESETS = List.of(
            CASH,
            new MasterAccount("FOOD", "食費", Kind.EXPENSE, true),
            new MasterAccount("HOUSEHOLD_GOODS", "日用品", Kind.EXPENSE, true),
            new MasterAccount("TRANSPORT", "交通費", Kind.EXPENSE, true),
            new MasterAccount("GASOLINE", "ガソリン代", Kind.EXPENSE, true),
            new MasterAccount("WATER", "水道", Kind.EXPENSE, true),
            new MasterAccount("GAS", "ガス", Kind.EXPENSE, true),
            new MasterAccount("ELECTRICITY", "電気", Kind.EXPENSE, true),
            new MasterAccount("FIXED_LINE", "固定回線", Kind.EXPENSE, true),
            new MasterAccount("MOBILE_LINE", "携帯回線", Kind.EXPENSE, true),
            new MasterAccount("MISC_EXPENSE", "雑費", Kind.EXPENSE, true),
            new MasterAccount("HOUSING", "住居費", Kind.EXPENSE, true),
            new MasterAccount("MEDICAL", "医療費", Kind.EXPENSE, true),
            new MasterAccount("INSURANCE", "保険料", Kind.EXPENSE, true),
            new MasterAccount("SOCIAL_EXPENSE", "交際費", Kind.EXPENSE, true),
            new MasterAccount("CLOTHING_BEAUTY", "衣服美容費", Kind.EXPENSE, true),
            new MasterAccount("LEISURE", "趣味娯楽費", Kind.EXPENSE, true),
            new MasterAccount("SALARY", "給料", Kind.INCOME, true),
            new MasterAccount("PENSION", "年金", Kind.INCOME, true),
            new MasterAccount("BENEFITS", "給付金", Kind.INCOME, true));

    public static boolean acceptsId(String id, Kind kind) {
        if (id.matches("MST-[a-f0-9-]{36}")) {
            return true;
        }
        return PRESETS.stream().anyMatch(preset -> preset.id().equals(id) && preset.kind() == kind);
    }

    public enum Classification {
        ASSET("資産"), LIABILITY("負債"), EXPENSE("費用"), REVENUE("収益");

        private final String label;

        Classification(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum Kind {
        CASH("現金", Classification.ASSET), DEPOSIT("預金", Classification.ASSET),
        CARD("カード未払金", Classification.LIABILITY), LOAN("借入金", Classification.LIABILITY),
        EXPENSE("費目", Classification.EXPENSE), INCOME("収入科目", Classification.REVENUE);

        private final String label;
        private final Classification classification;

        Kind(String label, Classification classification) {
            this.label = label;
            this.classification = classification;
        }

        public String label() {
            return label;
        }

        public boolean isAccount() {
            return classification == Classification.ASSET || classification == Classification.LIABILITY;
        }

        public Classification classification() {
            return classification;
        }

        public static Kind parse(String label) {
            return Arrays.stream(values()).filter(kind -> kind.label.equals(label.strip())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("科目マスタにない区分です。"));
        }
    }
}
