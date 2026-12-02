package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;

import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.callbacks.IModalCallback;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.modals.Modal;

import pro.eng.yui.app.kakeibot.data.remote.GoogleSheets;
import pro.eng.yui.app.kakeibot.data.local.SpreadsheetConfig;
import pro.eng.yui.app.kakeibot.domain.model.SpreadsheetId;

public final class KakeiInteractions extends ListenerAdapter {
    private static final String OPEN_SPREADSHEET = "kakei:config:spreadsheet";
    private static final String SAVE_SPREADSHEET = "kakei:config:spreadsheet:save";
    private static final String SPREADSHEET_INPUT = "spreadsheet";
    private static final String ADMIN_ONLY = "設定を開けるのは管理者だけです。";

    private final String administratorId;
    private final Set<String> allowedUsers;
    private final SpreadsheetConfig spreadsheet;
    private final GoogleSheets googleSheets;

    public KakeiInteractions(String administratorId, Set<String> allowedUsers,
                             SpreadsheetConfig spreadsheet, GoogleSheets googleSheets) {
        this.administratorId = administratorId;
        this.allowedUsers = allowedUsers;
        this.spreadsheet = spreadsheet;
        this.googleSheets = googleSheets;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!KakeiCommands.NAME.equals(event.getName())) {
            return;
        }
        if ("config".equals(event.getSubcommandName()) && administratorId.equals(event.getUser().getId())) {
            OptionMapping section = event.getOption("section");
            if (section == null) {
                event.reply("設定項目を選んでください。").setEphemeral(true)
                        .addComponents(ActionRow.of(Button.primary(OPEN_SPREADSHEET, "スプレッドシート")))
                        .queue();
                return;
            }
            if (KakeiCommands.SPREADSHEET_SECTION.equals(section.getAsString())) {
                openSpreadsheet(event);
                return;
            }
        }
        event.reply(response(event)).setEphemeral(true).queue();
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        if (!OPEN_SPREADSHEET.equals(event.getComponentId())) {
            return;
        }
        if (!administratorId.equals(event.getUser().getId())) {
            event.reply(ADMIN_ONLY).setEphemeral(true).queue();
            return;
        }
        openSpreadsheet(event);
    }

    private <T extends IModalCallback & IReplyCallback> void openSpreadsheet(T interaction) {
        String currentId;
        try {
            currentId = spreadsheet.currentId();
        } catch (IOException failure) {
            interaction.reply("保存済みのスプレッドシート設定を読み込めませんでした。").setEphemeral(true).queue();
            return;
        }
        TextInput.Builder input = TextInput.create(SPREADSHEET_INPUT, TextInputStyle.SHORT)
                .setRequired(true)
                .setMaxLength(1000);
        if (!currentId.isEmpty()) {
            input.setValue(currentId);
        }
        Modal modal = Modal.create(SAVE_SPREADSHEET, "スプレッドシート設定")
                .addComponents(Label.of("Google スプレッドシートの URL または ID", input.build()))
                .build();
        interaction.replyModal(modal).queue();
    }

    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        if (!SAVE_SPREADSHEET.equals(event.getModalId())) {
            return;
        }
        if (!administratorId.equals(event.getUser().getId())) {
            event.reply(ADMIN_ONLY).setEphemeral(true).queue();
            return;
        }
        String id;
        try {
            var input = event.getValue(SPREADSHEET_INPUT);
            id = SpreadsheetId.parse(input == null ? "" : input.getAsString());
        } catch (IllegalArgumentException failure) {
            event.reply("Google スプレッドシートの共有 URL または ID を入力してください。")
                    .setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue(hook -> Thread.startVirtualThread(
                () -> hook.editOriginal(connectSpreadsheet(id)).queue()));
    }

    private String connectSpreadsheet(String id) {
        try {
            String error = googleSheets.checkAccess(id);
            if (error != null) {
                return error;
            }
            spreadsheet.save(id);
            return "スプレッドシートの閲覧を確認し、設定を保存しました。";
        } catch (IOException failure) {
            return "スプレッドシート設定の保存に失敗しました。";
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return "スプレッドシートの接続確認が中断されました。";
        }
    }

    private String response(SlashCommandInteractionEvent event) {
        String userId = event.getUser().getId();
        if (!administratorId.equals(userId) && !allowedUsers.contains(userId)) {
            return "家計ぼっとの利用が許可されていません。";
        }
        String command = event.getSubcommandName();
        if ("config".equals(command) && !administratorId.equals(userId)) {
            return ADMIN_ONLY;
        }

        String error = validateDates(event.getOption("date"), event.getOption("period"));
        if (error == null && "plan".equals(event.getSubcommandGroup())) {
            error = validatePlan(event);
        }
        if (error != null) {
            return error;
        }
        return "家計ぼっとは起動中です。この操作の処理は準備中です。";
    }

    private static String validateDates(OptionMapping date, OptionMapping period) {
        if (date != null) {
            try {
                parseDate(date.getAsString());
            } catch (DateTimeParseException failure) {
                return "日付は YYYY-MM-DD 形式で指定してください。";
            }
        }
        if (period != null) {
            String[] dates = period.getAsString().split("[〜～]", -1);
            try {
                if (dates.length == 2) {
                    if (parseDate(dates[0]).isAfter(parseDate(dates[1]))) {
                        return "終了日は開始日以降を指定してください。";
                    }
                    return null;
                }
            } catch (DateTimeParseException failure) {
                // Use the same guidance for malformed ranges and invalid dates.
            }
            return "期間は YYYY-MM-DD〜YYYY-MM-DD 形式で指定してください。";
        }
        return null;
    }

    private static LocalDate parseDate(String value) {
        String date = value.strip();
        if (!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw new DateTimeParseException("Invalid date format", date, 0);
        }
        return LocalDate.parse(date);
    }

    private static String validatePlan(SlashCommandInteractionEvent event) {
        OptionMapping type = event.getOption("type");
        String direction = type == null ? "" : type.getAsString();
        if (!direction.equals("in") && !direction.equals("out")) {
            return "予定の種別を指定してください。";
        }
        boolean incoming = direction.equals("in");
        boolean category = event.getOption("category") != null;
        if ("add".equals(event.getSubcommandName())) {
            boolean title = event.getOption("title") != null;
            boolean amount = event.getOption("amount") != null;
            if (incoming && (!category || !amount || title)) {
                return "入金予定には収入科目と予定金額を指定してください。支払内容は支払予定の項目です。";
            }
            if (!incoming && (!title || category || amount || event.getOption("memo") != null)) {
                return "支払予定には支払内容を指定してください。収入科目・予定金額・メモは入金予定の項目です。";
            }
        }
        if ("list".equals(event.getSubcommandName())
                && (incoming ? event.getOption("state") != null : category || event.getOption("period") != null)) {
            return "入金予定は期間・収入科目、支払予定は支払状態で絞り込めます。";
        }
        if ("status".equals(event.getSubcommandName()) && incoming) {
            return "支払状態を変更できるのは支払予定だけです。";
        }
        return null;
    }
}
