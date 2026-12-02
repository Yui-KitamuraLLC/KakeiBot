package pro.eng.yui.app.kakeibot.domain.model;

import java.time.LocalDate;
import java.util.UUID;

public record Plan(String id, Type type, Details details, boolean paid, boolean alerted, String revision) {
    public enum Type {
        IN, OUT
    }

    public record Details(String date, boolean fixedDate, String title, String category, String categoryName,
                          long amount, String memo) {
    }

    public Plan(String id, Type type, Details details) {
        this(id, type, details, false, false, UUID.randomUUID().toString());
    }

    public Plan edit(Details updated) {
        return new Plan(id, type, updated, paid, alerted && day().equals(effectiveDay(updated)),
                UUID.randomUUID().toString());
    }

    public LocalDate day() {
        return effectiveDay(details);
    }

    private LocalDate effectiveDay(Details values) {
        LocalDate date = LocalDate.parse(values.date());
        if (values.fixedDate()) {
            return date;
        }
        return switch (date.getDayOfWeek()) {
            case SATURDAY -> date.plusDays(type == Type.IN ? -1 : 2);
            case SUNDAY -> date.plusDays(type == Type.IN ? -2 : 1);
            default -> date;
        };
    }

    public Plan setPaid(boolean value) {
        return new Plan(id, type, details, value, alerted, UUID.randomUUID().toString());
    }

    public Plan markAlerted() {
        return new Plan(id, type, details, paid, true, revision);
    }
}
