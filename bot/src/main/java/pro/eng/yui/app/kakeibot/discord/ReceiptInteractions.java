package pro.eng.yui.app.kakeibot.discord;

import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Predicate;

import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.Interaction;
import net.dv8tion.jda.api.modals.Modal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pro.eng.yui.app.kakeibot.domain.model.JournalSubmission;

final class ReceiptInteractions extends ListenerAdapter {
    private static final Logger LOG = LoggerFactory.getLogger(ReceiptInteractions.class);
    private static final String START = "kakei:receipt:";
    private static final String BUTTON = "支出記帳開始";
    private static final String NOT_ALLOWED = "設定済みのレシート受付チャンネルで、画像を投稿した利用許可済みのユーザーが記帳できます。";

    private final Predicate<String> mayUse;
    private final Predicate<String> receiptChannel;
    private final BiFunction<String, JournalSubmission, RegistrationResult> register;

    record RegistrationResult(boolean registered, String message) {}

    ReceiptInteractions(Predicate<String> mayUse, Predicate<String> receiptChannel,
                        BiFunction<String, JournalSubmission, RegistrationResult> register) {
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
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (!id.startsWith(START)) {
            return;
        }
        if (sourceMessageId(id, event.getUser().getId(), event.getChannel().getId()) == null) {
            event.reply(NOT_ALLOWED).setEphemeral(true).queue();
            return;
        }
        event.replyModal(Modal.create(id, "レシートの支出記帳")
                .addComponents(
                        field("amount", "金額（円）", 15, true, TextInputStyle.SHORT),
                        field("category", "費目（名前または科目ID）", 80, true, TextInputStyle.SHORT),
                        field("from", "支払元（名前または科目ID）", 80, true, TextInputStyle.SHORT),
                        field("date", "取引日（YYYY-MM-DD、空欄なら今日）", 10, false, TextInputStyle.SHORT),
                        field("memo", "メモ", 1000, false, TextInputStyle.PARAGRAPH))
                .build()).queue();
    }

    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        String id = event.getModalId();
        if (!id.startsWith(START)) {
            return;
        }
        String user = event.getUser().getId();
        String messageId = sourceMessageId(id, user, event.getChannel().getId());
        if (messageId == null) {
            event.reply(NOT_ALLOWED).setEphemeral(true).queue();
            return;
        }
        JournalSubmission request;
        try {
            String date = JournalInteractions.value(event, "date");
            request = new JournalSubmission(KakeiInteractions.discordOperationId(messageId), JournalSubmission.Type.OUT,
                    date.isEmpty() ? null : KakeiInteractions.parseDate(date),
                    JournalInteractions.amount(JournalInteractions.value(event, "amount"), false),
                    JournalInteractions.value(event, "category"), JournalInteractions.value(event, "from"), "", "",
                    JournalInteractions.value(event, "memo"), receiptUrl(event, messageId));
        } catch (DateTimeParseException failure) {
            event.reply("日付は YYYY-MM-DD 形式で指定してください。").setEphemeral(true).queue();
            return;
        } catch (IllegalArgumentException failure) {
            event.reply(failure.getMessage()).setEphemeral(true).queue();
            return;
        }
        Message prompt = event.getMessage();
        event.deferReply(false).queue(hook -> Thread.startVirtualThread(() -> {
            RegistrationResult result = register.apply(user, request);
            hook.editOriginal(result.message()).setAllowedMentions(List.of()).queue();
            if (result.registered() && prompt != null) {
                prompt.editMessageComponents(List.of()).queue(ignored -> {},
                        failure -> LOG.debug("Could not remove the receipt button.", failure));
            }
        }));
    }

    private static String receiptUrl(Interaction event, String messageId) {
        String guild = event.isFromGuild() ? event.getGuild().getId() : "@me";
        return "https://discord.com/channels/" + guild + "/" + event.getChannel().getId() + "/" + messageId;
    }

    static String componentId(String authorId, String messageId) {
        return START + authorId + ":" + messageId;
    }

    String sourceMessageId(String id, String userId, String channelId) {
        String prefix = START + userId + ":";
        return id.startsWith(prefix) && id.length() > prefix.length() && mayUse.test(userId) && receiptChannel.test(channelId)
                ? id.substring(prefix.length()) : null;
    }

    private static Label field(String id, String label, int length, boolean required, TextInputStyle style) {
        return Label.of(label, TextInput.create(id, style).setRequired(required).setMaxLength(length).build());
    }
}
