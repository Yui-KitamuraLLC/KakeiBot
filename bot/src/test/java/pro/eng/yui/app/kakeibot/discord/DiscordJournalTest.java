package pro.eng.yui.app.kakeibot.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.modals.Modal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pro.eng.yui.app.kakeibot.data.local.ReceiptChannel;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;
import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission.Type;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;
import pro.eng.yui.app.kakeibot.domain.model.MasterAccount.Kind;

final class DiscordJournalTest {
    @Test
    void transactionsUseFormsWithEligibleAccounts() {
        var subcommands = KakeiCommands.definition().getSubcommands();
        for (String command : List.of("in", "out", "move")) {
            var options = subcommands.stream().filter(subcommand -> subcommand.getName().equals(command))
                    .findFirst().orElseThrow().getOptions();
            assertEquals(command.equals("out") ? List.of("receipt") : List.of(),
                    options.stream().map(option -> option.getName()).toList());
            assertTrue(options.stream().noneMatch(option -> option.isRequired()));
        }
        var master = List.of(MasterAccount.CASH, new MasterAccount("DEPOSIT", "銀行", Kind.DEPOSIT, true),
                new MasterAccount("CARD", "カード", Kind.CARD, true), new MasterAccount("LOAN", "借入金", Kind.LOAN, true),
                new MasterAccount("SALARY", "給与", Kind.INCOME, true), new MasterAccount("FOOD", "食費", Kind.EXPENSE, true),
                new MasterAccount("OLD", "旧費目", Kind.EXPENSE, false));
        Modal income = TransactionForm.create(Type.IN, "book", "", master);
        Modal expense = TransactionForm.create(Type.OUT, "book", "", master);
        Modal transfer = TransactionForm.create(Type.MOVE, "book", "", master);
        assertEquals(List.of("SALARY"), choiceIds(income, 1));
        assertEquals(List.of("FOOD"), choiceIds(expense, 1));
        assertEquals(List.of("CASH", "DEPOSIT"), choiceIds(income, 2));
        assertEquals(List.of("CASH", "DEPOSIT", "CARD"), choiceIds(expense, 2));
        assertEquals("振替元", transfer.getComponents().get(1).asLabel().getLabel());
        assertEquals("振替先", transfer.getComponents().get(2).asLabel().getLabel());
        assertEquals(List.of("CASH", "DEPOSIT", "CARD", "LOAN"), choiceIds(transfer, 1));
        assertEquals(choiceIds(transfer, 1), choiceIds(transfer, 2));
        assertEquals(Type.MOVE, TransactionForm.actionType(transfer.getId()));
        assertEquals(Type.MOVE, TransactionForm.actionType(TransactionForm.openId(Type.MOVE, "")));
        assertNotEquals(income.getId(), expense.getId());
        assertNotEquals(income.getId(), TransactionForm.modalId(Type.IN, "another-book", ""));
    }

    @Test
    void oversizedChoiceListUsesAccountIdInput() {
        var master = new ArrayList<>(MasterAccount.PRESETS);
        for (int index = 0; index < 26; index++) {
            master.add(new MasterAccount("EXTRA" + index, "費目 " + index, Kind.EXPENSE, true));
        }
        Modal expense = TransactionForm.create(Type.OUT, "book", "", master);
        var category = expense.getComponents().get(1).asLabel().getChild().asTextInput();
        assertEquals("category", category.getCustomId());
        assertEquals(List.of("CASH"), choiceIds(expense, 2));
    }

    @Test
    void manualReceiptLinkSurvivesTheFallbackButtonAndExpenseForm() {
        String message = KakeiInteractions.receiptMessageId("https://discord.com/channels/1/2/321", "1", "2");
        String button = TransactionForm.openId(Type.OUT, message);
        Modal expense = TransactionForm.create(Type.OUT, "book", TransactionForm.receiptMessage(button),
                MasterAccount.PRESETS);
        assertEquals("レシート付き支出を登録", expense.getTitle());
        assertEquals("321", TransactionForm.receiptMessage(expense.getId()));
        assertEquals(Type.OUT, TransactionForm.actionType(expense.getId()));
        assertEquals("", TransactionForm.receiptMessage(TransactionForm.modalId(Type.OUT, "book", "")));
    }

    private static List<String> choiceIds(Modal modal, int field) {
        return modal.getComponents().get(field).asLabel().getChild().asStringSelectMenu()
                .getOptions().stream().map(SelectOption::getValue).toList();
    }

    @Test
    void offersReceiptButtonOnlyForAnAllowedHumanImagePost() {
        var photo = attachment("receipt.png", "image/png", 100);
        var document = attachment("document.pdf", "application/pdf", -1);
        assertTrue(ReceiptInteractions.offersReceipt(message(false, false, photo), "123"::equals));
        assertFalse(ReceiptInteractions.offersReceipt(message(true, false, photo), "123"::equals));
        assertFalse(ReceiptInteractions.offersReceipt(message(false, true, photo), "123"::equals));
        assertFalse(ReceiptInteractions.offersReceipt(message(false, false, document), "123"::equals));
        assertFalse(ReceiptInteractions.offersReceipt(message(false, false), "123"::equals));
        assertFalse(ReceiptInteractions.offersReceipt(message(false, false, photo), "456"::equals));
    }

    @Test
    void usesTheSameSourcePostForTheButtonAndModalAndChecksThePoster() {
        var receipts = new ReceiptInteractions(user -> !user.equals("456"), "789"::equals,
                (user, request) -> new ReceiptInteractions.RegistrationResult(true, ""));
        String button = ReceiptInteractions.componentId("123", "321");
        assertEquals("321", receipts.sourceMessageId(button, "123", "789"));
        assertNull(receipts.sourceMessageId(button, "123", "780"));
        assertNull(receipts.sourceMessageId(button, "124", "789"));
        assertNull(receipts.sourceMessageId(ReceiptInteractions.componentId("456", "321"), "456", "789"));
    }

    @Test
    void usesOnlyTheSavedReceiptChannelAfterRestart(@TempDir Path state) throws Exception {
        var channel = new ReceiptChannel(state);
        assertFalse(channel.matches("789"));
        channel.save("789");
        assertTrue(new ReceiptChannel(state).matches("789"));
        channel.save("790");
        assertFalse(channel.matches("789"));
        assertTrue(new ReceiptChannel(state).matches("790"));
    }

    @Test
    void resolvesReceiptFormNamesAndKeepsTheSourceLink() {
        var request = new JournalSubmission(KakeiInteractions.discordOperationId("321"), JournalSubmission.Type.OUT,
                null, 1200, "食費", "現金", "", "", "昼食", "https://discord.com/channels/1/2/321");
        var resolved = KakeiInteractions.receiptAccountIds(request, MasterAccount.PRESETS);
        assertEquals("FOOD", resolved.category());
        assertEquals("CASH", resolved.from());
        assertEquals(request.receiptUrl(), resolved.receiptUrl());
        assertEquals(request.operationId(), resolved.operationId());
    }

    private static Message.Attachment attachment(String name, String contentType, int width) {
        return new Message.Attachment(1, "https://example.invalid/file", "https://example.invalid/file", name, null,
                contentType, 10, width, width, 0, false, null, 0, null, null);
    }

    private static Message message(boolean bot, boolean webhook, Message.Attachment... attachments) {
        User author = stub(User.class, Map.of("isBot", bot, "isSystem", false, "getId", "123"));
        return stub(Message.class, Map.of("getAuthor", author, "isWebhookMessage", webhook,
                "getAttachments", List.of(attachments)));
    }

    private static <T> T stub(Class<T> type, Map<String, Object> methods) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> methods.get(method.getName())));
    }

    @Test
    void acceptsOnlyMessageLinksForTheCurrentChannel() {
        String prefix = "https://discord.com/channels/1/2/";
        assertEquals("3", KakeiInteractions.receiptMessageId(prefix + "3", "1", "2"));
        assertEquals("3", KakeiInteractions.receiptMessageId("https://discord.com/channels/@me/2/3", "@me", "2"));
        assertThrows(IllegalArgumentException.class, () -> KakeiInteractions.receiptMessageId(prefix + "3", "1", "4"));
        assertThrows(IllegalArgumentException.class, () -> KakeiInteractions.receiptMessageId(prefix + "3?x=1", "1", "2"));
        assertThrows(IllegalArgumentException.class,
                () -> KakeiInteractions.receiptMessageId(prefix + "18446744073709551616", "1", "2"));
    }

    @Test
    void periodPresetsAndShortJapaneseDateInputsIncludeBothEndpoints() {
        LocalDate today = LocalDate.of(2026, 1, 3);
        var last = JournalInteractions.Period.preset("last", today);
        assertEquals(LocalDate.of(2025, 12, 1), last.start());
        assertEquals(LocalDate.of(2025, 12, 31), last.end());
        assertEquals(LocalDate.of(2025, 12, 28), JournalInteractions.Period.preset("week", today).start());
        assertEquals(LocalDate.of(2026, 1, 31), JournalInteractions.Period.preset("month", today).end());
        var custom = JournalInteractions.Period.parse("1/2", "", today);
        assertEquals(LocalDate.of(2026, 1, 2), custom.start());
        assertEquals(today, custom.end());
        assertEquals(today, JournalInteractions.Period.parse("2026/1/2", "2026-01-03", today).end());
        assertThrows(IllegalArgumentException.class, () -> JournalInteractions.Period.parse("2/30", "", today));
        assertThrows(IllegalArgumentException.class, () -> JournalInteractions.Period.parse("1/3", "1/2", today));
    }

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
                "BENEFITS", "", "CASH", "", "").entry("TRN-26120003", date, master, "Discord");
        assertEquals("FOOD", purchase.debit());
        assertEquals("CARD", purchase.credit());
        assertEquals("CARD", payment.debit());
        assertEquals("CASH", payment.credit());
        assertEquals("CASH", income.debit());
        assertEquals("BENEFITS", income.credit());
        String purchaseMessage = KakeiInteractions.registrationMessage(purchase, master);
        assertTrue(purchaseMessage.contains("1,200 円"));
        assertTrue(purchaseMessage.contains("TRN-26120001"));
        assertTrue(purchaseMessage.contains("借方 食費 / 貸方 クレジットカード"));
        assertTrue(KakeiInteractions.registrationMessage(payment, master).contains("借方 クレジットカード / 貸方 現金"));
        assertTrue(KakeiInteractions.registrationMessage(income, master).contains("借方 現金 / 貸方 給付金"));
        assertEquals(key, KakeiInteractions.discordOperationId("123456789012345678"));
        assertNotEquals(key, KakeiInteractions.discordOperationId("123456789012345679"));
    }
}
