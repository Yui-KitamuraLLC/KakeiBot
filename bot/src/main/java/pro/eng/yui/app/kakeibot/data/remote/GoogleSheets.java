package pro.eng.yui.app.kakeibot.data.remote;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;

public final class GoogleSheets {
    private static final String CREDENTIALS_ENV = "KAKEIBOT_GOOGLE_CREDENTIALS_FILE";
    private static final String READ_ONLY_SCOPE = "https://www.googleapis.com/auth/spreadsheets.readonly";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public String checkAccess(String id) throws InterruptedException {
        String keyFile = System.getenv(CREDENTIALS_ENV);
        if (keyFile == null || keyFile.isBlank()) {
            return "Bot の Google サービスアカウントが未設定です。";
        }

        String token;
        try (var key = Files.newInputStream(Path.of(keyFile))) {
            GoogleCredentials credentials = ServiceAccountCredentials.fromStream(key)
                    .createScoped(List.of(READ_ONLY_SCOPE));
            token = credentials.refreshAccessToken().getTokenValue();
        } catch (IOException | IllegalArgumentException failure) {
            return "Google サービスアカウントで認証できませんでした。Bot の認証設定を確認してください。";
        }

        HttpRequest request = HttpRequest.newBuilder(URI.create(
                        "https://sheets.googleapis.com/v4/spreadsheets/" + id + "?fields=spreadsheetId"))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        try {
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            return switch (status) {
                case 200 -> null;
                case 400, 404 -> "スプレッドシートを開けませんでした。URL または ID と共有設定を確認してください。";
                case 403 -> "Google Sheets API の有効化と、サービスアカウントへの共有設定を確認してください。";
                default -> "Google Sheets API で接続を確認できませんでした。時間をおいて再試行してください。";
            };
        } catch (IOException failure) {
            return "Google Sheets API との通信に失敗しました。時間をおいて再試行してください。";
        }
    }
}
