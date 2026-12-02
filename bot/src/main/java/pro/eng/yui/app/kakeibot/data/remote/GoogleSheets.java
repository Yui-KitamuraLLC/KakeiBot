package pro.eng.yui.app.kakeibot.data.remote;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import pro.eng.yui.app.kakeibot.domain.model.MasterAccount;

public final class GoogleSheets {
    private static final String CREDENTIALS_ENV = "KAKEIBOT_GOOGLE_CREDENTIALS_FILE";
    private static final String READ_ONLY_SCOPE = "https://www.googleapis.com/auth/spreadsheets.readonly";
    private static final String WRITE_SCOPE = "https://www.googleapis.com/auth/spreadsheets";
    private static final String SHEETS_URL = "https://sheets.googleapis.com/v4/spreadsheets/";
    private static final String LAYOUT_FIELDS =
            "sheets(properties(title,sheetType,gridProperties(rowCount,columnCount)),"
                    + "protectedRanges(range,warningOnly,unprotectedRanges))";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ReentrantLock masterWriteLock = new ReentrantLock();

    public String checkLayout(String id) throws InterruptedException {
        String token;
        try {
            token = accessToken(READ_ONLY_SCOPE);
        } catch (IOException failure) {
            return failure.getMessage();
        }

        String spreadsheet = SHEETS_URL + id;
        try {
            HttpResponse<String> metadata = get(spreadsheet + "?fields=" + encode(LAYOUT_FIELDS), token);
            if (metadata.statusCode() != 200) {
                return requestFailure(metadata.statusCode());
            }
            SpreadsheetLayout layout = new SpreadsheetLayout(DataObject.fromJson(metadata.body()));
            List<String> ranges = layout.ranges();
            if (ranges.isEmpty()) {
                return layout.result(DataArray.empty());
            }
            String rangeQuery = ranges.stream().map(range -> "ranges=" + encode(range))
                    .collect(Collectors.joining("&"));
            HttpResponse<String> values = get(spreadsheet + "/values:batchGet"
                    + "?majorDimension=ROWS&valueRenderOption=FORMULA&fields=valueRanges(values)&" + rangeQuery, token);
            if (values.statusCode() != 200) {
                return requestFailure(values.statusCode());
            }
            String findings = layout.result(DataObject.fromJson(values.body()).getArray("valueRanges"));
            if (findings == null) {
                try {
                    readMaster(id, token);
                } catch (MasterFormatException failure) {
                    return failure.getMessage();
                }
            }
            return findings;
        } catch (IOException failure) {
            return "Google Sheets API との通信に失敗しました。時間をおいて再試行してください。";
        } catch (RuntimeException failure) {
            return "Google Sheets API からシート構成を取得できませんでした。";
        }
    }

    public List<MasterAccount> readMaster(String id) throws IOException, InterruptedException {
        return readMaster(id, accessToken(READ_ONLY_SCOPE));
    }

    private List<MasterAccount> readMaster(String id, String token) throws IOException, InterruptedException {
        HttpResponse<String> response = get(SHEETS_URL + id + "/values/" + masterRange("A1:E")
                + "?valueRenderOption=UNFORMATTED_VALUE", token);
        if (response.statusCode() != 200) {
            throw new IOException("科目マスタを読み込めませんでした。");
        }
        return parseMaster(response.body());
    }

    static List<MasterAccount> parseMaster(String json) throws IOException {
        List<MasterAccount> accounts = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        try {
            DataArray rows = DataObject.fromJson(json).optArray("values").orElseGet(DataArray::empty);
            if (rows.isEmpty() || !rows.getArray(0).toList().equals(SpreadsheetLayout.MASTER_HEADERS)) {
                throw new IllegalArgumentException("Invalid account header.");
            }
            for (int index = 1; index < rows.length(); index++) {
                DataArray row = rows.getArray(index);
                String accountId = row.getString(0);
                String name = row.getString(1);
                MasterAccount.Kind kind = MasterAccount.Kind.parse(row.getString(3));
                if (!MasterAccount.acceptsId(accountId, kind) || !ids.add(accountId)
                        || name.isBlank() || name.length() > 80
                        || !kind.classification().label().equals(row.getString(2))) {
                    throw new IllegalArgumentException("Invalid account ID, name, or classification.");
                }
                accounts.add(new MasterAccount(accountId, name, kind, row.getBoolean(4)));
            }
        } catch (RuntimeException failure) {
            throw new MasterFormatException("「科目マスタ」の列または値を確認してください。");
        }
        if (!accounts.contains(MasterAccount.CASH)) {
            throw new MasterFormatException("「科目マスタ」に既定の「現金」（CASH）を設定してください。");
        }
        return List.copyOf(accounts);
    }

    private static final class MasterFormatException extends IOException {
        MasterFormatException(String message) {
            super(message);
        }
    }

    public boolean addMasterAccount(String id, String name, MasterAccount.Kind kind)
            throws IOException, InterruptedException {
        masterWriteLock.lockInterruptibly();
        try {
            String token = accessToken(WRITE_SCOPE);
            List<MasterAccount> accounts = readMaster(id, token);
            if (accounts.stream().anyMatch(entry -> entry.name().equals(name)
                    && (entry.kind() == kind || entry.kind().isAccount() && kind.isAccount()))) {
                return false;
            }
            DataArray row = DataArray.empty().add("MST-" + UUID.randomUUID())
                    .add(name).add(kind.classification().label()).add(kind.label()).add(true);
            DataObject payload = DataObject.empty().put("values", DataArray.empty().add(row));
            String url = SHEETS_URL + id + "/values/" + masterRange("A:E") + ":append"
                    + "?valueInputOption=RAW&insertDataOption=OVERWRITE";
            HttpRequest request = request(url, token).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build();
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status != 200) {
                throw new IOException("科目マスタに追加できませんでした。");
            }
            return true;
        } finally {
            masterWriteLock.unlock();
        }
    }

    private static String accessToken(String scope) throws IOException {
        String keyFile = System.getenv(CREDENTIALS_ENV);
        if (keyFile == null || keyFile.isBlank()) {
            throw new IOException("Bot の Google サービスアカウントが未設定です。");
        }
        try (var key = Files.newInputStream(Path.of(keyFile))) {
            GoogleCredentials credentials = ServiceAccountCredentials.fromStream(key).createScoped(List.of(scope));
            return credentials.refreshAccessToken().getTokenValue();
        } catch (IOException | IllegalArgumentException failure) {
            throw new IOException("Google サービスアカウントで認証できませんでした。Bot の認証設定を確認してください。");
        }
    }

    private HttpResponse<String> get(String url, String token) throws IOException, InterruptedException {
        return http.send(request(url, token).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder request(String url, String token) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String masterRange(String cells) {
        return encode("'" + SpreadsheetLayout.MASTER_NAME + "'!" + cells);
    }

    private static String requestFailure(int status) {
        return switch (status) {
            case 400, 404 -> "スプレッドシートを開けませんでした。URL または ID と共有設定を確認してください。";
            case 403 -> "Google Sheets API の有効化と、サービスアカウントへの共有設定を確認してください。";
            default -> "Google Sheets API で接続を確認できませんでした。時間をおいて再試行してください。";
        };
    }
}
