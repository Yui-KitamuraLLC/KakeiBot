package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

public final class GlobalCommandRegistration {
    private GlobalCommandRegistration() {
    }

    public static void register(String applicationId, String token) throws IOException, InterruptedException {
        DataObject definition = KakeiCommands.definition().toData();
        String commands = "https://discord.com/api/v10/applications/" + applicationId + "/commands";
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
            HttpRequest create = request(commands, token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(definition.toString()))
                    .build();
            DataObject registered = send(client, create);
            String id = registered.getString("id");
            if (!id.matches("[1-9][0-9]{0,19}")) {
                throw new IOException("Discord did not return a global command ID.");
            }

            DataObject readback = send(client, request(commands + "/" + id, token).GET().build());
            DataArray registeredOptions = readback.getArray("options");
            Set<String> expectedOperations = operations(definition.getArray("options"), "");
            if (!readback.getString("application_id").equals(applicationId)
                    || !readback.getString("name").equals(KakeiCommands.NAME)
                    || !operations(registeredOptions, "").equals(expectedOperations)) {
                throw new IOException("Discord global command readback is different from the command definition.");
            }
            if (!hasSpreadsheetChoice(registeredOptions)) {
                throw new IOException("Discord global /kakei config is missing the spreadsheet section.");
            }
            System.out.printf("Discord global /kakei verified (%d operations).%n", expectedOperations.size());
            System.out.println("Discord global /kakei config spreadsheet section verified.");
        }
    }

    private static HttpRequest.Builder request(String url, String token) {
        String version = Objects.requireNonNullElse(
                GlobalCommandRegistration.class.getPackage().getImplementationVersion(), "development");
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bot " + token)
                .header("User-Agent", "DiscordBot (https://github.com/Yui-KitamuraLLC/KakeiBot, " + version + ")");
    }

    private static DataObject send(HttpClient client, HttpRequest request) throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200 && response.statusCode() != 201) {
            throw new IOException("Discord global command " + request.method() + " failed (HTTP "
                    + response.statusCode() + ").");
        }
        return DataObject.fromJson(response.body());
    }

    private static Set<String> operations(DataArray options, String prefix) {
        Set<String> paths = new HashSet<>();
        for (int index = 0; index < options.length(); index++) {
            DataObject option = options.getObject(index);
            String name = prefix + option.getString("name");
            if (option.getInt("type") == 2) {
                paths.addAll(operations(option.getArray("options"), name + " "));
            } else if (option.getInt("type") == 1) {
                paths.add(name);
            }
        }
        return paths;
    }

    private static boolean hasSpreadsheetChoice(DataArray options) {
        return options.stream(DataArray::getObject)
                .filter(option -> option.getString("name").equals("config"))
                .flatMap(option -> option.optArray("options").stream())
                .flatMap(arguments -> arguments.stream(DataArray::getObject))
                .filter(argument -> argument.getString("name").equals("section"))
                .flatMap(argument -> argument.optArray("choices").stream())
                .flatMap(choices -> choices.stream(DataArray::getObject))
                .anyMatch(choice -> choice.getString("value").equals(KakeiCommands.SPREADSHEET_SECTION));
    }
}
