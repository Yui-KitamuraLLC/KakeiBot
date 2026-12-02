package pro.eng.yui.app.kakeibot.data.remote;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

final class SpreadsheetInstructions {
    static final String TITLE = "手順";

    private SpreadsheetInstructions() {}

    static int availableSheetId(DataObject spreadsheet) {
        Set<Integer> ids = new HashSet<>();
        DataArray sheets = spreadsheet.getArray("sheets");
        for (int index = 0; index < sheets.length(); index++) {
            DataObject properties = sheets.getObject(index).getObject("properties");
            if (TITLE.equals(properties.getString("title"))) {
                return -1;
            }
            ids.add(properties.getInt("sheetId", 0));
        }
        int candidate = 1;
        while (ids.contains(candidate)) {
            candidate++;
        }
        return candidate;
    }

    static DataArray requests(int sheetId, String editor) throws IOException {
        Object[][] cells = {
                {"項目", "Apps Script のセットアップ（任意）"},
                {"利用の目安", "Discord からだけ記帳する場合は、この設定を省略できます。"},
                {"Apps Script を開く", "このファイルで「拡張機能 → Apps Script」を開きます。既存のスクリプトがある場合はバックアップし、同名の関数や設定の衝突を確認してください。"},
                {"コードを設定", "B9 の Code.gs を Apps Script エディタにコピーします。セルを選択し、数式バーから複数行のコードをコピーできます。"},
                {"マニフェストを設定", "プロジェクト設定で「appsscript.json マニフェスト ファイルをエディタで表示する」を有効にし、B10 の内容を設定して保存します。既存プロジェクトでは必要なスコープをマージしてください。"},
                {"Bot に利用者を設定", "シートを開き直し、「家計ぼっと → 接続情報」で表示される aud と sub を運用担当者に伝えます。Bot 側の API 設定は B11 を参照してください。"},
                {"仕訳を登録", "入力画面に記入し、上部の「家計ぼっと」メニューで支出・収入・振替の登録を選びます。取消・訂正は入力画面の修正欄と「取引を修正」メニューを使います。初回は Google の許可画面が表示されます。"},
                {"再試行", "通信エラーのときは入力を変えずに同じメニューを実行してください。登録が確認できたら、変更されていない入力欄をクリアします。"},
                {"Code.gs", resource("Code.gs")},
                {"appsscript.json", resource("appsscript.json")},
                {"Bot 側の設定手順", "https://github.com/Yui-KitamuraLLC/KakeiBot/blob/main/docs/root/sheets-api.md"}
        };
        DataArray result = DataArray.empty();
        SpreadsheetInitializer.addTab(result, sheetId, TITLE, cells, DataArray.empty(), editor);
        result.add(columnWidth(sheetId, 0, 185)).add(columnWidth(sheetId, 1, 760));
        result.add(wrap(sheetId, 0, 8, "WRAP")).add(wrap(sheetId, 8, 10, "CLIP"));
        return result;
    }

    private static DataObject columnWidth(int sheetId, int column, int pixels) {
        DataObject range = DataObject.empty().put("sheetId", sheetId).put("dimension", "COLUMNS")
                .put("startIndex", column).put("endIndex", column + 1);
        return DataObject.empty().put("updateDimensionProperties", DataObject.empty().put("range", range)
                .put("properties", DataObject.empty().put("pixelSize", pixels)).put("fields", "pixelSize"));
    }

    private static DataObject wrap(int sheetId, int startRow, int endRow, String mode) {
        DataObject range = DataObject.empty().put("sheetId", sheetId)
                .put("startRowIndex", startRow).put("endRowIndex", endRow)
                .put("startColumnIndex", 1).put("endColumnIndex", 2);
        DataObject format = DataObject.empty().put("userEnteredFormat", DataObject.empty().put("wrapStrategy", mode));
        return DataObject.empty().put("repeatCell", DataObject.empty().put("range", range)
                .put("cell", format).put("fields", "userEnteredFormat.wrapStrategy"));
    }

    private static String resource(String name) throws IOException {
        try (var stream = SpreadsheetInstructions.class.getResourceAsStream("/apps-script/" + name)) {
            if (stream == null) {
                throw new IOException("Apps Script setup resource is missing.");
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
