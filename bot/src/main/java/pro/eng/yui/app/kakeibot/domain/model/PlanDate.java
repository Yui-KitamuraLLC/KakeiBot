package pro.eng.yui.app.kakeibot.domain.model;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

public record PlanDate(LocalDate once, int monthParity, int annualMonth, int dayOfMonth) {
    private static final Pattern RECURRING = Pattern.compile("(毎月|偶数月|奇数月)([0-9]{1,2})日");
    private static final Pattern ANNUAL = Pattern.compile("毎年([0-9]{1,2})月(?:([0-9]{1,2})日|末)");
    private static final String INVALID = "予定日は YYYY-MM-DD、毎月N日、月末、偶数月N日、奇数月N日"
            + "、毎年M月N日、毎年M月末 の形式で指定してください（Mは1〜12、Nは1〜31）。";

    public static PlanDate parse(String value) {
        if ("月末".equals(value) || "毎月末".equals(value)) {
            return new PlanDate(null, -1, 0, 31);
        }
        var recurring = RECURRING.matcher(value);
        if (recurring.matches()) {
            int day = Integer.parseInt(recurring.group(2));
            if (day >= 1 && day <= 31) {
                int parity = switch (recurring.group(1)) {
                    case "偶数月" -> 0;
                    case "奇数月" -> 1;
                    default -> -1;
                };
                return new PlanDate(null, parity, 0, day);
            }
        }
        var annual = ANNUAL.matcher(value);
        if (annual.matches()) {
            int month = Integer.parseInt(annual.group(1));
            String dayText = annual.group(2);
            int day = dayText == null ? 31 : Integer.parseInt(dayText);
            if (month >= 1 && month <= 12 && day >= 1 && day <= 31) {
                return new PlanDate(null, -1, month, day);
            }
        }
        if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            try {
                return new PlanDate(LocalDate.parse(value), -1, 0, 0);
            } catch (DateTimeParseException failure) {
                throw new IllegalArgumentException(INVALID, failure);
            }
        }
        throw new IllegalArgumentException(INVALID);
    }

    boolean includes(YearMonth month) {
        int value = month.getMonthValue();
        if (annualMonth != 0) {
            return value == annualMonth;
        }
        return monthParity < 0 || value % 2 == monthParity;
    }

    LocalDate in(YearMonth month) {
        return month.atDay(Math.min(dayOfMonth, month.lengthOfMonth()));
    }
}
