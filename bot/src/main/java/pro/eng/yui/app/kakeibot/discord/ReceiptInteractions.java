package pro.eng.yui.app.kakeibot.discord;

import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.function.Predicate;

import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.Interaction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;

final class ReceiptInteractions extends ListenerAdapter {
    private static final Logger LOG = LoggerFactory.getLogger(ReceiptInteractions.class);
    private static final String START = "kakei:receipt:";
    private static final String MODAL = "kakei:r:";
    private static final String BUTTON = "支出記帳開始";
    static final String NOT_ALLOWED = "設定済みのレシート受付チャンネルで、画像を投稿した利用許可済みのユーザーが記帳できます。";

    private final Predicate<String> mayUse;
    private final Predicate<String> receiptChannel;
    private final Registration register;

    @FunctionalInterface
    interface Registration {
        RegistrationResult register(String user, JournalSubmission request, String bookKey);
    }

    record RegistrationResult(boolean registered, String message) {}

    ReceiptInteractions(Predicate<String> mayUse, Predicate<String> receiptChannel,
                        Registration register) {
        this.mayUse = mayUse;
        this.receiptChannel = receiptChannel;
        this.register = register;
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        Message message = event.getMessage();
        if (!receiptChannel.test(event.getChannel().getId()) || !offersReceipt(message, mayUse)
                || !message.getChannel().canTalk()) {
            return;
        }
        String id = componentId(message.getAuthor().getId(), message.getId());
        message.reply("この画像を支出に紐づけて記帳できます。")
                .mentionRepliedUser(false).setAllowedMentions(List.of())
                .setComponents(ActionRow.of(Button.primary(id, BUTTON)))
                .queue(ignored -> {}, failure -> LOG.debug("Could not reply to the receipt image.", failure));
    }

    static boolean offersReceipt(Message message, Predicate<String> mayUse) {
        var author = message.getAuthor();
        return !author.isBot() && !author.isSystem() && !message.isWebhookMessage() && mayUse.test(author.getId())
                && message.getAttachments().stream().anyMatch(ReceiptInteractions::image);
    }

    private static boolean image(Message.Attachment attachment) {
        String contentType = attachment.getContentType();
        return attachment.isImage() || contentType != null && contentType.startsWith("image/");
    }

    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        String id = event.getModalId();
        if (id.startsWith(MODAL)) {
            id = START + id.substring(MODAL.length());
        }
        if (!isReceiptAction(id)) {
            return;
        }
        String user = event.getUser().getId();
        String[] parts = id.substring(START.length()).split(":", 4);
        String sourceAction = buttonId(id);
        String bookKey = parts.length >= 3 ? parts[2] : "";
        String messageId = sourceMessageId(sourceAction, user, event.getChannel().getId());
        if (messageId == null) {
            event.reply(NOT_ALLOWED).setEphemeral(true).queue();
            return;
        }
        JournalSubmission request;
        long promptId;
        try {
            promptId = parts.length == 4 ? Long.parseUnsignedLong(parts[3], 36) : 0;
            String date = JournalInteractions.value(event, "date");
            request = new JournalSubmission(KakeiInteractions.discordOperationId(messageId), JournalSubmission.Type.OUT,
                    date.isEmpty() ? null : KakeiInteractions.parseDate(date),
                    JournalInteractions.amount(JournalInteractions.value(event, "amount"), false),
                    TransactionForm.value(event, "category"), TransactionForm.value(event, "from"), "", "",
                    JournalInteractions.value(event, "memo"), receiptUrl(event, messageId));
        } catch (DateTimeParseException failure) {
            event.reply("日付は YYYY-MM-DD 形式で指定してください。").setEphemeral(true).queue();
            return;
        } catch (IllegalArgumentException failure) {
            event.reply(failure.getMessage()).setEphemeral(true).queue();
            return;
        }
        event.deferReply(false).queue(hook -> Thread.startVirtualThread(() -> {
            RegistrationResult result = register.register(user, request, bookKey);
            hook.editOriginal(result.message()).setAllowedMentions(List.of()).queue();
            if (result.registered()) {
                if (promptId == 0) {
                    removeButton(event.getMessage(), sourceAction);
                } else {
                    event.getChannel().retrieveMessageById(promptId)
                            .queue(prompt -> removeButton(prompt, sourceAction),
                                    failure -> LOG.debug("Could not retrieve the receipt prompt.", failure));
                }
            }
        }));
    }

    private static void removeButton(Message prompt, String buttonId) {
        if (prompt != null && prompt.getComponentTree().find(Button.class,
                button -> buttonId.equals(button.getCustomId())).isPresent()) {
            prompt.editMessageComponents(List.of()).queue(ignored -> {},
                    failure -> LOG.debug("Could not remove the receipt button.", failure));
        }
    }

    private static String receiptUrl(Interaction event, String messageId) {
        String guild = event.isFromGuild() ? event.getGuild().getId() : "@me";
        return "https://discord.com/channels/" + guild + "/" + event.getChannel().getId() + "/" + messageId;
    }

    static String componentId(String authorId, String messageId) {
        return START + authorId + ":" + messageId;
    }

    static boolean isReceiptAction(String id) {
        return id.startsWith(START);
    }

    static String modalId(String sourceAction, String book) {
        String buttonId = buttonId(sourceAction);
        String bookKey = TransactionForm.bookKey(book);
        if (buttonId.equals(sourceAction)) {
            return sourceAction + ":" + bookKey;
        }
        // Keep the modal ID within Discord's 100-character limit with three snowflakes and the book key.
        return MODAL + buttonId.substring(START.length()) + ":" + bookKey + sourceAction.substring(buttonId.length());
    }

    static String withPrompt(String buttonId, long promptId) {
        return buttonId + ":" + Long.toUnsignedString(promptId, 36);
    }

    static String buttonId(String sourceAction) {
        int messageSeparator = sourceAction.indexOf(':', START.length());
        int promptSeparator = messageSeparator < 0 ? -1 : sourceAction.indexOf(':', messageSeparator + 1);
        return promptSeparator < 0 ? sourceAction : sourceAction.substring(0, promptSeparator);
    }

    String sourceMessageId(String id, String userId, String channelId) {
        String prefix = START + userId + ":";
        return id.startsWith(prefix) && id.substring(prefix.length()).matches("[1-9][0-9]{0,19}")
                && mayUse.test(userId) && receiptChannel.test(channelId)
                ? id.substring(prefix.length()) : null;
    }
}
