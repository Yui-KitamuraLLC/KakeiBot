package pro.eng.yui.app.kakeibot.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;

import org.junit.jupiter.api.Test;

import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;

final class DiscordJournalTest {
    @Test
    void mapsCreditCardPurchaseReimbursementAndIncomeToTheirLedgerSides() {
        var master = new ArrayList<>(MasterAccount.PRESETS);
        master.add(new MasterAccount("CARD", "クレジットカード", MasterAccount.Kind.CARD, true));
        var date = LocalDate.of(2026, 12, 2);
        var key = KakeiInteractions.discordOperationId("123456789012345678");
        var purchase = new JournalSubmission(key, JournalSubmission.Type.OUT, date, 1200,
                "FOOD", "CARD", "", "", "昼食").entry("TRN-26120001", date, master, "Discord");
        var payment = new JournalSubmission(key, JournalSubmission.Type.MOVE, date, 1200,
                "", "CASH", "CARD", "", "").entry("TRN-26120002", date, master, "Discord");
        var income = new JournalSubmission(key, JournalSubmission.Type.IN, date, 10000,
                "SALARY", "", "CASH", "", "").entry("TRN-26120003", date, master, "Discord");
        assertEquals("FOOD", purchase.debit());
        assertEquals("CARD", purchase.credit());
        assertEquals("CARD", payment.debit());
        assertEquals("CASH", payment.credit());
        assertEquals("CASH", income.debit());
        assertEquals("SALARY", income.credit());
        assertTrue(KakeiInteractions.registrationMessage(purchase).contains("1,200 円"));
        assertTrue(KakeiInteractions.registrationMessage(purchase).contains("TRN-26120001"));
        assertEquals(key, KakeiInteractions.discordOperationId("123456789012345678"));
        assertNotEquals(key, KakeiInteractions.discordOperationId("123456789012345679"));
    }
}
