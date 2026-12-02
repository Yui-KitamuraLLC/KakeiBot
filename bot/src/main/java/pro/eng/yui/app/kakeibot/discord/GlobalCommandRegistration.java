package pro.eng.yui.app.kakeibot.discord;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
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
            Set<String> expectedOperations = operations(definition.getArray("options"), "");
            if (!readback.getString("application_id").equals(applicationId)
                    || !readback.getString("name").equals(KakeiCommands.NAME)
                    || !operations(readback.getArray("options"), "").equals(expectedOperations)) {
                throw new IOException("Discord global command readback is different from the command definition.");
            }
            System.out.printf("Discord global /kakei verified (%d operations).%n", expectedOperations.size());
        }
    }

    private static HttpRequest.Builder request(String url, String token) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bot " + token)
                .header("User-Agent", "DiscordBot (https://github.com/Yui-KitamuraLLC/KakeiBot, 0.1.0)");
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
}
