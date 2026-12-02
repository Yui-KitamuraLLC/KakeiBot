package pro.eng.yui.app.kakeibot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.entities.Activity;

import pro.eng.yui.app.kakeibot.discord.GlobalCommandRegistration;
import pro.eng.yui.app.kakeibot.discord.KakeiCommands;
import pro.eng.yui.app.kakeibot.discord.KakeiInteractions;
import pro.eng.yui.app.kakeibot.discord.PlanAlerts;
import pro.eng.yui.app.kakeibot.data.remote.GoogleSheets;
import pro.eng.yui.app.kakeibot.data.remote.JournalStore;
import pro.eng.yui.app.kakeibot.data.local.DiscordUsers;
import pro.eng.yui.app.kakeibot.data.local.ReceiptChannel;
import pro.eng.yui.app.kakeibot.data.local.SpreadsheetConfig;
import pro.eng.yui.app.kakeibot.data.local.PlanStore;
import pro.eng.yui.app.kakeibot.data.remote.PlanSheet;
import pro.eng.yui.app.kakeibot.http.JournalApi;

public final class BotMain {
    private BotMain() {
    }

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--print-commands")) {
            String json = KakeiCommands.definition().toData().toPrettyString();
            System.out.writeBytes((json + System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
            return;
        }
        boolean registerOnly = args.length == 1 && args[0].equals("--register-commands");
        if (args.length != 0 && !registerOnly) {
            System.err.println("Usage: java -jar kakeibot.jar [--print-commands | --register-commands]");
            System.exit(2);
        }

        String applicationId;
        String token;
        String administratorId = null;
        Set<String> allowedUsers = Set.of();
        try {
            applicationId = snowflake(required("KAKEIBOT_DISCORD_APPLICATION_ID"), "KAKEIBOT_DISCORD_APPLICATION_ID");
            token = required("KAKEIBOT_DISCORD_TOKEN");
            if (!registerOnly) {
                administratorId = snowflake(required("KAKEIBOT_ADMIN_USER_ID"), "KAKEIBOT_ADMIN_USER_ID");
                allowedUsers = allowedUsers();
            }
        } catch (IllegalArgumentException failure) {
            System.err.println(failure.getMessage());
            System.exit(1);
            return;
        }

        JDA bot = null;
        try {
            if (registerOnly) {
                GlobalCommandRegistration.register(applicationId, token);
                return;
            }
            bot = JDABuilder.createLight(token,
                            List.of(GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT))
                    .setEnableShutdownHook(false)
                    .build();
            JDA runningBot = bot;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(runningBot), "kakeibot-shutdown"));
            bot.awaitReady();
            if (!bot.getSelfUser().getId().equals(applicationId)) {
                throw new IOException("The connected bot does not match KAKEIBOT_DISCORD_APPLICATION_ID.");
            }
            GlobalCommandRegistration.register(applicationId, token);
            Path stateDirectory = Path.of(System.getenv().getOrDefault("STATE_DIRECTORY", ".kakeibot"));
            SpreadsheetConfig spreadsheet = new SpreadsheetConfig(stateDirectory);
            GoogleSheets sheets = new GoogleSheets();
            JournalStore journal = new JournalStore(sheets);
            JournalApi journalApi = JournalApi.startFromEnvironment(spreadsheet, journal);
            if (journalApi != null) {
                Runtime.getRuntime().addShutdownHook(new Thread(journalApi::close, "kakeibot-api-shutdown"));
            }
            DiscordUsers users = new DiscordUsers(stateDirectory, allowedUsers);
            PlanStore planStore = new PlanStore(stateDirectory, spreadsheet, new PlanSheet(sheets));
            var interactions = new KakeiInteractions(administratorId, users, spreadsheet, sheets, journal, planStore,
                    new ReceiptChannel(stateDirectory));
            bot.addEventListener(interactions, interactions.receipts());
            var alerts = PlanAlerts.start(bot, planStore, interactions::mayUse);
            Runtime.getRuntime().addShutdownHook(new Thread(alerts::shutdownNow, "kakeibot-alerts-shutdown"));
            String version = BotMain.class.getPackage().getImplementationVersion();
            if (version != null) {
                bot.getPresence().setActivity(Activity.customStatus("v" + version));
            }
            System.out.println("BOT_READY kakeibot");
            Thread.startVirtualThread(() -> prepareSavedSpreadsheet(spreadsheet, sheets));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            startupFailed(bot, "Startup interrupted.");
        } catch (IOException failure) {
            startupFailed(bot, failure.getMessage());
        } catch (RuntimeException failure) {
            startupFailed(bot, failure.getClass().getSimpleName());
        }
    }

    private static void prepareSavedSpreadsheet(SpreadsheetConfig spreadsheet, GoogleSheets sheets) {
        try {
            String id = spreadsheet.currentId();
            if (id.isEmpty()) {
                System.out.println("No linked spreadsheet is configured.");
                return;
            }
            sheets.prepareReports(id);
            System.out.println("Linked spreadsheet reports verified.");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return;
        } catch (IOException | RuntimeException failure) {
            System.out.println("Linked spreadsheet report preparation failed.");
        }
        try {
            String id = spreadsheet.currentId();
            if (!id.isEmpty()) {
                sheets.prepareInputRules(id);
                System.out.println("Linked spreadsheet input rules ready.");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return;
        } catch (IOException | RuntimeException failure) {
            System.out.println("Linked spreadsheet input rules could not be prepared.");
        }
        try {
            // The sheet-entry instructions remain optional even if the service account cannot add a tab.
            // Resolve the ID again so this does not use a previously selected book after a configuration change.
            String id = spreadsheet.currentId();
            if (!id.isEmpty()) {
                sheets.addInstructions(id);
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failure) {
            System.out.println("Optional Apps Script instructions could not be added.");
        }
    }

    private static Set<String> allowedUsers() {
        String ids = System.getenv("KAKEIBOT_ALLOWED_USER_IDS");
        if (ids == null || ids.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(ids.split(",", -1))
                .map(String::strip)
                .map(id -> snowflake(id, "KAKEIBOT_ALLOWED_USER_IDS"))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required.");
        }
        return value.strip();
    }

    private static String snowflake(String value, String name) {
        try {
            if (value.matches("[1-9][0-9]{0,19}")) {
                Long.parseUnsignedLong(value);
                return value;
            }
        } catch (NumberFormatException failure) {
            // The error below identifies the setting without including its value.
        }
        throw new IllegalArgumentException(name + " must contain valid Discord IDs.");
    }

    private static void startupFailed(JDA bot, String reason) {
        System.err.println("KakeiBot startup failed. " + reason);
        if (bot != null) {
            bot.shutdownNow();
        }
        System.exit(1);
    }

    private static void stop(JDA bot) {
        bot.shutdown();
        try {
            if (!bot.awaitShutdown(Duration.ofSeconds(8))) {
                bot.shutdownNow();
            }
        } catch (InterruptedException failure) {
            bot.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
