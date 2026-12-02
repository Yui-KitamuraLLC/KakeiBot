package pro.eng.yui.app.kakeibot.domain.model;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public record Plan(String id, Type type, Details details, boolean paid, boolean alerted, String revision,
                   String startsOn, Set<String> paidDates, Set<String> alertedDates) {
    public Plan {
        startsOn = startsOn == null ? "" : startsOn;
        paidDates = paidDates == null ? Set.of() : Set.copyOf(paidDates);
        alertedDates = alertedDates == null ? Set.of() : Set.copyOf(alertedDates);
    }

    public enum Type {
        IN, OUT
    }

    public record Details(String date, boolean fixedDate, String title, String category, String categoryName,
                          long amount, String memo) {
    }

    public Plan(String id, Type type, Details details) {
        this(id, type, details, "");
    }

    public Plan(String id, Type type, Details details, String startsOn) {
        this(id, type, details, false, false, UUID.randomUUID().toString(), startsOn, Set.of(), Set.of());
    }

    public Plan edit(Details updated) {
        return edit(updated, null);
    }

    public Plan edit(Details updated, LocalDate today) {
        PlanDate before = PlanDate.parse(details.date());
        PlanDate after = PlanDate.parse(updated.date());
        boolean beforeRecurring = before.once() == null;
        boolean afterRecurring = after.once() == null;
        boolean sameSchedule = before.equals(after) && details.fixedDate() == updated.fixedDate();
        String start = afterRecurring ? (sameSchedule ? startsOn : today.toString()) : "";
        return new Plan(id, type, updated, !beforeRecurring && !afterRecurring && paid,
                !beforeRecurring && !afterRecurring && alerted
                        && day().equals(effectiveDay(after.once(), updated.fixedDate())),
                UUID.randomUUID().toString(), start, sameSchedule ? paidDates : Set.of(),
                sameSchedule ? alertedDates : Set.of());
    }

    public LocalDate day() {
        return effectiveDay(LocalDate.parse(details.date()), details.fixedDate());
    }

    public boolean recurring() {
        return PlanDate.parse(details.date()).once() == null;
    }

    public LocalDate nextDay(LocalDate from) {
        return occurrence(from, 1);
    }

    public LocalDate latestDay(LocalDate through) {
        return occurrence(through, -1);
    }

    private LocalDate occurrence(LocalDate boundary, int direction) {
        PlanDate schedule = PlanDate.parse(details.date());
        if (schedule.once() != null) {
            return day();
        }
        LocalDate start = LocalDate.parse(startsOn);
        LocalDate limit = boundary.isBefore(start) ? start : boundary;
        YearMonth month = YearMonth.from(limit).minusMonths(direction);
        while (true) {
            if (schedule.includes(month)) {
                LocalDate candidate = effectiveDay(schedule.in(month), details.fixedDate());
                if (direction < 0 && candidate.isBefore(start)) {
                    return null;
                }
                if (direction > 0 ? !candidate.isBefore(limit) : !candidate.isAfter(boundary)) {
                    return candidate;
                }
            }
            month = month.plusMonths(direction);
        }
    }

    private LocalDate effectiveDay(LocalDate date, boolean fixedDate) {
        if (fixedDate) {
            return date;
        }
        return switch (date.getDayOfWeek()) {
            case SATURDAY -> date.plusDays(type == Type.IN ? -1 : 2);
            case SUNDAY -> date.plusDays(type == Type.IN ? -2 : 1);
            default -> date;
        };
    }

    public Plan setPaid(boolean value) {
        return setPaid(day(), value);
    }

    public boolean paidOn(LocalDate date) {
        return recurring() ? paidDates.contains(date.toString()) : paid;
    }

    public boolean alertedOn(LocalDate date) {
        return recurring() ? alertedDates.contains(date.toString()) : alerted;
    }

    public boolean occursOn(LocalDate date) {
        return date.equals(nextDay(date));
    }

    public Plan setPaid(LocalDate date, boolean value) {
        if (!occursOn(date)) {
            throw new IllegalArgumentException("指定日はこの予定の支払期限に該当しません。");
        }
        if (paidOn(date) == value) {
            return this;
        }
        Set<String> dates = new HashSet<>(paidDates);
        if (value) {
            dates.add(date.toString());
        } else {
            dates.remove(date.toString());
        }
        return new Plan(id, type, details, recurring() ? paid : value, alerted, UUID.randomUUID().toString(),
                startsOn, recurring() ? dates : Set.of(), alertedDates);
    }

    public Plan markAlerted(LocalDate date) {
        Set<String> dates = new HashSet<>(alertedDates);
        dates.add(date.toString());
        return new Plan(id, type, details, paid, !recurring(), revision, startsOn, paidDates,
                recurring() ? dates : Set.of());
    }
}
