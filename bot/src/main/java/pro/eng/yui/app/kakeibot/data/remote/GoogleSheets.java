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
            "sheets(properties(sheetId,title,sheetType,gridProperties(rowCount,columnCount)),"
                    + "protectedRanges(range,warningOnly,unprotectedRanges))";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ReentrantLock masterWriteLock = new ReentrantLock();

    public LinkCheck checkLayout(String id) throws InterruptedException {
        try {
            String token = accessToken(READ_ONLY_SCOPE);
            LayoutRead inspection = readLayout(id, token);
            String findings = inspection.layout().result(inspection.values());
            if (findings == null) {
                readMaster(id, token);
                return new LinkCheck(null, false);
            }
            return new LinkCheck(findings, true);
        } catch (MasterFormatException failure) {
            return new LinkCheck(failure.getMessage(), true);
        } catch (SheetsFailure failure) {
            return new LinkCheck(failure.getMessage(), false);
        } catch (IOException failure) {
            return new LinkCheck("Google Sheets API との通信に失敗しました。時間をおいて再試行してください。", false);
        } catch (RuntimeException failure) {
            return new LinkCheck("Google Sheets API からシート構成を取得できませんでした。", false);
        }
    }

    public String initializeLayout(String id) throws InterruptedException {
        try {
            Access access = access(WRITE_SCOPE);
            LayoutRead inspection = readLayout(id, access.token());
            String conflicts = SpreadsheetLayout.summarize(inspection.layout().existingFindings(inspection.values()));
            if (conflicts != null) {
                return "既存のタブに構成の相違があるため、初期化を中止しました。\n" + conflicts;
            }
            boolean masterMissing = inspection.layout().missingSheets().stream()
                    .anyMatch(spec -> SpreadsheetLayout.MASTER_NAME.equals(spec.title()));
            if (!masterMissing) {
                readMaster(id, access.token());
            }
            DataArray requests = SpreadsheetInitializer.requests(inspection.layout(), access.email());
            if (requests.isEmpty()) {
                return null;
            }
            DataObject payload = DataObject.empty().put("requests", requests);
            HttpRequest write = request(SHEETS_URL + id + ":batchUpdate", access.token())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build();
            int status = http.send(write, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status == 403) {
                return "初期化には Bot のサービスアカウントの編集権限が必要です。";
            }
            if (status != 200) {
                return "スプレッドシートを初期化できませんでした。タブ構成を確認して再試行してください。";
            }
            String findings = checkLayout(id).message();
            return findings == null ? null : "初期化後の照合に失敗しました。\n" + findings;
        } catch (MasterFormatException failure) {
            return "既存の科目マスタに構成の相違があるため、初期化を中止しました。\n" + failure.getMessage();
        } catch (SheetsFailure failure) {
            return failure.getMessage();
        } catch (IOException | RuntimeException failure) {
            return "初期化の結果を確認できませんでした。時間をおいて再試行してください。";
        }
    }

    private LayoutRead readLayout(String id, String token) throws IOException, InterruptedException {
        String spreadsheet = SHEETS_URL + id;
        SpreadsheetLayout layout = new SpreadsheetLayout(read(spreadsheet + "?fields=" + encode(LAYOUT_FIELDS), token));
        List<String> ranges = layout.ranges();
        if (ranges.isEmpty()) {
            return new LayoutRead(layout, DataArray.empty());
        }
        String rangeQuery = ranges.stream().map(range -> "ranges=" + encode(range))
                .collect(Collectors.joining("&"));
        DataObject values = read(spreadsheet + "/values:batchGet"
                + "?majorDimension=ROWS&valueRenderOption=FORMULA&fields=valueRanges(values)&" + rangeQuery, token);
        return new LayoutRead(layout, values.getArray("valueRanges"));
    }

    public record LinkCheck(String message, boolean canInitialize) {}

    private record LayoutRead(SpreadsheetLayout layout, DataArray values) {}

    private record Access(String token, String email) {}

    public List<MasterAccount> readMaster(String id) throws IOException, InterruptedException {
        return readMaster(id, accessToken(READ_ONLY_SCOPE));
    }

    private List<MasterAccount> readMaster(String id, String token) throws IOException, InterruptedException {
        HttpResponse<String> response = get(SHEETS_URL + id + "/values/" + masterRange("A1:E")
                + "?valueRenderOption=UNFORMATTED_VALUE", token);
        if (response.statusCode() != 200) {
            throw new SheetsFailure(requestFailure(response.statusCode()));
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

    private static final class SheetsFailure extends IOException {
        SheetsFailure(String message) {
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
        return access(scope).token();
    }

    private static Access access(String scope) throws IOException {
        String keyFile = System.getenv(CREDENTIALS_ENV);
        if (keyFile == null || keyFile.isBlank()) {
            throw new SheetsFailure("Bot の Google サービスアカウントが未設定です。");
        }
        try (var key = Files.newInputStream(Path.of(keyFile))) {
            ServiceAccountCredentials credentials = ServiceAccountCredentials.fromStream(key);
            String token = credentials.createScoped(List.of(scope)).refreshAccessToken().getTokenValue();
            return new Access(token, credentials.getClientEmail());
        } catch (IOException | IllegalArgumentException failure) {
            throw new SheetsFailure("Google サービスアカウントで認証できませんでした。Bot の認証設定を確認してください。");
        }
    }

    private DataObject read(String url, String token) throws IOException, InterruptedException {
        HttpResponse<String> response = get(url, token);
        if (response.statusCode() != 200) {
            throw new SheetsFailure(requestFailure(response.statusCode()));
        }
        return DataObject.fromJson(response.body());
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
