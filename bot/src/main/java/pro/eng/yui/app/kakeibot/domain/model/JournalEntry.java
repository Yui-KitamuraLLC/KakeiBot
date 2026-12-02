package pro.eng.yui.app.kakeibot.domain.model;

import java.time.LocalDate;

public record JournalEntry(String id, LocalDate date, String debit, String credit, long amount, String memo,
                           String source) {}
