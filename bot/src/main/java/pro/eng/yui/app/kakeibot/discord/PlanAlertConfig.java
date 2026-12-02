package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.function.Predicate;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.checkbox.Checkbox;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.selections.EntitySelectMenu;
import net.dv8tion.jda.api.components.selections.EntitySelectMenu.DefaultValue;
import net.dv8tion.jda.api.components.selections.EntitySelectMenu.SelectTarget;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.interactions.callbacks.IModalCallback;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.modals.Modal;
import pro.eng.yui.app.kakeibot.data.local.PlanStore;
import pro.eng.yui.app.kakeibot.data.local.PlanStore.AlertSettings;

final class PlanAlertConfig {
    static final String OPEN = "kakei:config:alerts";
    static final String SAVE = "kakei:config:alerts:save";

    private final PlanStore store;
    private final Predicate<String> allowedUser;

    PlanAlertConfig(PlanStore store, Predicate<String> allowedUser) {
        this.store = store;
        this.allowedUser = allowedUser;
    }

    <T extends IModalCallback & IReplyCallback> void open(T event) {
        var guild = event.getGuild();
        if (guild == null) {
            event.reply("期限通知の設定は Discord サーバー内で開いてください。").queue();
            return;
        }
        try {
            AlertSettings settings = store.snapshot().alerts();
            var channels = EntitySelectMenu.create("channel", SelectTarget.CHANNEL)
                    .setChannelTypes(ChannelType.TEXT).setRequired(false);
            var users = EntitySelectMenu.create("user", SelectTarget.USER).setRequired(false);
            if (!settings.channelId().isEmpty() && guild.getTextChannelById(settings.channelId()) != null) {
                channels.setDefaultValues(DefaultValue.channel(settings.channelId()));
                if (allowedUser.test(settings.userId())) {
                    users.setDefaultValues(DefaultValue.user(settings.userId()));
                }
            }
            event.replyModal(Modal.create(SAVE, "支払期限の通知設定")
                    .addComponents(Label.of("期限通知を有効にする", Checkbox.of("enabled", settings.enabled())),
                            Label.of("投稿先のテキストチャンネル", channels.build()),
                            Label.of("メンションする利用許可済みユーザー", users.build()),
                            Label.of("期限の何日前か（当日なら0）", TextInput.create("days", TextInputStyle.SHORT)
                                    .setMaxLength(10).setValue(Integer.toString(settings.daysBefore())).build()),
                            Label.of("通知時刻（JST、HH:mm）", TextInput.create("time", TextInputStyle.SHORT)
                                    .setMaxLength(5).setValue(settings.time()).build()))
                    .build()).queue();
        } catch (IOException failure) {
            event.reply("保存済みの期限通知設定を読み込めませんでした。").queue();
        }
    }

    void save(ModalInteractionEvent event) {
        var enabledField = event.getValue("enabled");
        boolean enabled = enabledField != null && enabledField.getAsBoolean();
        event.deferReply(false).queue(hook -> Thread.startVirtualThread(() ->
                hook.editOriginal(saveSettings(event, enabled)).setAllowedMentions(List.of()).queue()));
    }

    private String saveSettings(ModalInteractionEvent event, boolean enabled) {
        try {
            if (!enabled) {
                var current = store.snapshot().alerts();
                store.saveAlerts(new AlertSettings(false, current.channelId(), current.userId(),
                        current.daysBefore(), current.time()));
                return "支払期限の通知を無効にしました。";
            }
            String channelId = selected(event, "channel");
            String userId = selected(event, "user");
            var guild = event.getGuild();
            var channel = guild == null || channelId.isEmpty() ? null : guild.getTextChannelById(channelId);
            if (channel == null || !channel.canTalk()) {
                return "Bot が投稿できる、このサーバーのテキストチャンネルを選んでください。";
            }
            var userField = event.getValue("user");
            if (userId.isEmpty() || !allowedUser.test(userId) || userField.getAsMentions().getMembers().stream()
                    .noneMatch(member -> member.getId().equals(userId) && member.hasPermission(channel, Permission.VIEW_CHANNEL))) {
                return "投稿先を閲覧できる、利用許可済みのサーバーメンバーを選んでください。";
            }
            String days = event.getValue("days").getAsString().strip();
            String time = event.getValue("time").getAsString().strip();
            if (!days.matches("[0-9]{1,10}") || !time.matches("[0-9]{2}:[0-9]{2}")) {
                return "通知日数には0以上の整数、時刻には HH:mm を入力してください。";
            }
            int daysBefore = Integer.parseInt(days);
            LocalTime.parse(time);
            store.saveAlerts(new AlertSettings(true, channelId, userId, daysBefore, time));
            return "支払期限の通知を有効にしました。<#" + channelId + "> で <@" + userId + "> に、期限の"
                    + daysBefore + "日前の " + time + "（JST）に通知します。";
        } catch (DateTimeParseException | NumberFormatException failure) {
            return "通知日数には0以上の整数、時刻には有効な HH:mm を入力してください。";
        } catch (IOException failure) {
            return "期限通知設定を保存できませんでした。";
        }
    }

    private static String selected(ModalInteractionEvent event, String id) {
        var value = event.getValue(id);
        return value == null ? "" : value.getAsStringList().stream().findFirst().orElse("");
    }
}
