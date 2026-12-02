package pro.eng.yui.app.kakeibot.domain.model;

import java.time.LocalDate;
import java.util.Map;
import java.util.stream.Stream;

public record JournalEntry(String id, LocalDate date, String debit, String credit, long amount, String memo,
                           String source, String receiptUrl) {
    public JournalEntry(String id, LocalDate date, String debit, String credit, long amount, String memo,
                        String source) {
        this(id, date, debit, credit, amount, memo, source, "");
    }

    public static Stream<JournalEntry> effective(Map<String, JournalEntry> entries) {
        return entries.values().stream()
                .filter(entry -> !entry.id().startsWith("TRN-")
                        || !entries.containsKey("FIX-" + entry.id().substring(4)))
                .map(entry -> {
                    if (!entry.id().startsWith("FIX-")) {
                        return entry;
                    }
                    JournalEntry original = entries.get("TRN-" + entry.id().substring(4));
                    return original == null ? entry : new JournalEntry(entry.id(), original.date(), entry.debit(),
                            entry.credit(), entry.amount(), entry.memo(), entry.source(), entry.receiptUrl());
                });
    }
}
