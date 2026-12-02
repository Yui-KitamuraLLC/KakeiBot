package pro.eng.yui.app.kakeibot.discord;

import java.util.List;

import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.interactions.DiscordLocale;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandGroupData;

public final class KakeiCommands {
    static final String NAME = "kakei";
    static final String SPREADSHEET_SECTION = "spreadsheet";
    static final List<Command.Choice> PLAN_TYPES = List.of(
            new Command.Choice("入金予定", "in"), new Command.Choice("支払予定", "out"));

    private KakeiCommands() {
    }

    public static SlashCommandData definition() {
        return Commands.slash(NAME, "家計ぼっとの取引・予定・設定")
                .addSubcommands(
                        new SubcommandData("out", "支出を登録する").addOptions(
                                amount(true), masterOption("category", "費目", true), masterOption("from", "支払元", true),
                                date(false, "取引日"), memo(),
                                text("receipt", "同じチャンネルに投稿したレシート画像のメッセージリンク", false)
                                        .setMaxLength(150)),
                        new SubcommandData("in", "収入を登録する").addOptions(
                                amount(true), masterOption("category", "収入科目", true), masterOption("to", "入金先", true),
                                date(false, "取引日"), memo()),
                        new SubcommandData("move", "振替を登録する").addOptions(
                                amount(true), masterOption("from", "振替元", true), masterOption("to", "振替先", true),
                                date(false, "取引日"), memo()),
                        new SubcommandData("view", "今後の予定・現預金と指定期間の帳票を確認する").addOptions(period(false)),
                        new SubcommandData("fix", "取引を取り消すか訂正する").addOptions(
                                text("id", "取引ID", true)),
                        new SubcommandData("config", "家計簿の設定を開く").addOptions(
                                text("section", "設定項目", false)
                                        .addChoice("利用者", "users")
                                        .addChoice("口座", "accounts")
                                        .addChoice("科目", "categories")
                                        .addChoice("開始残高", "opening")
                                        .addChoice("スプレッドシート", SPREADSHEET_SECTION)
                                        .addChoice("期限通知", "alerts"),
                                new OptionData(OptionType.CHANNEL, "receipt", "レシート画像を受け付けるチャンネル", false)
                                        .setChannelTypes(ChannelType.TEXT)))
                .addSubcommandGroups(plan());
    }

    private static SubcommandGroupData plan() {
        return new SubcommandGroupData("plan", "入金予定と支払予定を管理する").addSubcommands(
                new SubcommandData("add", "予定を登録する").addOptions(
                        planType().setAutoComplete(true),
                        text("date", "YYYY-MM-DD、毎月N日、月末、偶数月N日、奇数月N日、毎年M月N日、毎年M月末", true),
                        masterOption("category", "収入科目（入金予定）", false), amount(false), memo().setMaxLength(500),
                        text("title", "支払内容（支払予定）", false).setMaxLength(120),
                        new OptionData(OptionType.BOOLEAN, "static", "土日でも入力日を使う", false)),
                new SubcommandData("list", "予定を表示する").addOptions(
                        planType().setAutoComplete(true), period(false), masterOption("category", "収入科目（入金予定）", false),
                        text("state", "支払状態（支払予定）", false)
                                .addChoice("未払い", "unpaid")
                                .addChoice("支払済み", "paid")
                                .addChoice("すべて", "all")),
                new SubcommandData("edit", "予定を編集する").addOptions(planType().addChoices(PLAN_TYPES), planId()),
                new SubcommandData("status", "支払状態を変更する").addOptions(
                        text("type", "予定の種別", true).addChoice("支払予定", "out"), planId(),
                        new OptionData(OptionType.BOOLEAN, "paid", "支払済みかどうか", true),
                        date(false, "対象の支払期限（YYYY-MM-DD、繰り返しの各回）")),
                new SubcommandData("remove", "予定を削除する").addOptions(planType().addChoices(PLAN_TYPES), planId()));
    }

    private static OptionData text(String name, String description, boolean required) {
        return new OptionData(OptionType.STRING, name, description, required);
    }

    private static OptionData masterOption(String name, String description, boolean required) {
        return text(name, description, required).setAutoComplete(true);
    }

    private static OptionData amount(boolean required) {
        String description = required ? "金額（円）" : "予定金額（円、入金予定）";
        return new OptionData(OptionType.INTEGER, "amount", description, required).setMinValue(1);
    }

    private static OptionData date(boolean required, String label) {
        return text("date", label + "（YYYY-MM-DD）", required);
    }

    private static OptionData period(boolean required) {
        return text("period", "期間（YYYY-MM-DD〜YYYY-MM-DD）", required)
                .setNameLocalization(DiscordLocale.JAPANESE, "期間");
    }

    private static OptionData memo() {
        return text("memo", "メモ", false);
    }

    private static OptionData planType() {
        return text("type", "予定の種別", true);
    }

    private static OptionData planId() {
        return text("id", "予定ID", true);
    }
}
