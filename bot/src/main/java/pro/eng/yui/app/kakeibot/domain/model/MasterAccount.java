package pro.eng.yui.app.kakeibot.domain.model;

import java.util.Arrays;
import java.util.Set;

public record MasterAccount(String id, String name, Kind kind, boolean enabled) {
    public static final MasterAccount CASH = new MasterAccount("CASH", "現金", Kind.CASH, true);

    private static final Set<String> PRESET_EXPENSE_IDS = Set.of(
            "FOOD", "HOUSEHOLD_GOODS", "TRANSPORT", "GASOLINE", "WATER", "GAS", "ELECTRICITY",
            "FIXED_LINE", "MOBILE_LINE", "MISC_EXPENSE", "HOUSING", "MEDICAL", "INSURANCE",
            "SOCIAL_EXPENSE", "CLOTHING_BEAUTY", "LEISURE");
    private static final Set<String> PRESET_INCOME_IDS = Set.of("SALARY", "PENSION", "BENEFITS");

    public static boolean acceptsId(String id, Kind kind) {
        if (id.matches("MST-[a-f0-9-]{36}")) {
            return true;
        }
        return switch (kind) {
            case CASH -> CASH.id().equals(id);
            case EXPENSE -> PRESET_EXPENSE_IDS.contains(id);
            case INCOME -> PRESET_INCOME_IDS.contains(id);
            default -> false;
        };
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
