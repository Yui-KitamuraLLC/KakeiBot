package pro.eng.yui.kakeibot;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;

import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;

final class KakeiInteractions extends ListenerAdapter {
    private final String administratorId;
    private final Set<String> allowedUsers;

    KakeiInteractions(String administratorId, Set<String> allowedUsers) {
        this.administratorId = administratorId;
        this.allowedUsers = allowedUsers;
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!KakeiCommands.NAME.equals(event.getName())) {
            return;
        }
        event.reply(response(event)).setEphemeral(true).queue();
    }

    private String response(SlashCommandInteractionEvent event) {
        String userId = event.getUser().getId();
        if (!administratorId.equals(userId) && !allowedUsers.contains(userId)) {
            return "家計ぼっとの利用が許可されていません。";
        }
        String command = event.getSubcommandName();
        if ("config".equals(command) && !administratorId.equals(userId)) {
            return "設定を開けるのは管理者だけです。";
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
