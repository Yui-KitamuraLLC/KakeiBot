# スプレッドシートから仕訳を登録する API

シートからの登録を使う場合は、任意の「手順」タブにある `Code.gs` と `appsscript.json` をシートに紐づく Apps Script に設定する。設定後にシートを開き直すと「家計ぼっと」メニューから支出・収入・振替を登録できる。Apps Script が `POST /product/kkbot/v1/api` を呼び出し、Bot が設定済みの連携先と科目マスタを確認して仕訳を一件登録する。登録した仕訳は「仕訳帳」で確認できる。VPS の公開先は `https://133.167.65.231/product/kkbot/v1/api`。

「手順」タブを追加できない環境でも、リポジトリのファイルを使って設定できる。[Code.gs](../../bot/src/main/resources/apps-script/Code.gs) · [appsscript.json](../../bot/src/main/resources/apps-script/appsscript.json)

設定済みのシートで借入金などを支払元に使う場合は、シートに紐づく Apps Script の `Code.gs` を更新する。[最新版の Code.gs](../../bot/src/main/resources/apps-script/Code.gs)

## Bot の設定

VPS では `/etc/kakeibot.env` に以下を設定する。

| 設定 | 値 |
|---|---|
| `KAKEIBOT_SHEETS_API_PORT` | Bot のループバック待受ポート。Nginx の転送先と合わせる。省略時は HTTP API が無効。 |
| `KAKEIBOT_SHEETS_API_AUDIENCE` | 使用する Apps Script が発行する Google ID トークンの `aud`。 |
| `KAKEIBOT_SHEETS_API_GOOGLE_SUBJECTS` | 仕訳登録を許可する Google アカウントの `sub` をカンマ区切りで指定する。 |

サービスアカウントには、連携先ファイルと仕訳・帳票の保護領域への編集権限が必要。Bot の初期化で作成したタブの保護には、このサービスアカウントの編集権限が含まれる。[Bot の起動と配備](bot-operations.md)

マニフェストには `openid`、対象のシートを操作する権限、HTTP 呼び出しと UI の権限を指定する。「家計ぼっと → 接続情報」に表示される `aud` と許可対象者の `sub` を Bot に設定する。スクリプトは登録時に ID トークンを取得し、`Authorization: Bearer <ID token>` ヘッダーに入れる。Bot は Google の署名・発行元・有効期限・`aud` を検証し、`sub` で登録を許可する。[Apps Script の ID トークン](https://developers.google.com/apps-script/reference/script/script-app#getIdentityToken()) · [Google Auth Library のトークン検証](https://docs.cloud.google.com/java/getting-started/getting-started-with-google-auth-library)

## リクエスト

`Content-Type: application/json` で送る。以下は現金で食費を支払った例。

```json
{
  "spreadsheetId": "ExampleSpreadsheetId0123456789",
  "operationId": "9264e158-1d6b-4a12-bd47-9f82ad82e401",
  "type": "out",
  "date": "2026-12-02",
  "amount": 1200,
  "category": "FOOD",
  "from": "CASH",
  "counterparty": "スーパー",
  "memo": "昼食"
}
```

| `type` | 操作 | 追加の必須項目 |
|---|---|---|
| `out` | 支出 | `category` 費目、`from` 支払元 |
| `in` | 収入 | `category` 収入科目、`to` 入金先 |
| `move` | 振替 | `from` 引出し元、`to` 払込み先 |

- `spreadsheetId` は現在の入力シートのファイル ID。Bot の設定済み連携先と一致する必要がある。
- `operationId` は登録操作ごとの UUID。応答が途切れた場合は、同じ入力内容と同じ UUID を使って再送する。
- `amount` は1円以上15桁以内の JSON 整数。任意の `date` は `YYYY-MM-DD` 形式で2000年から2099年の範囲。省略すると JST の当日を採用する。
- 科目と口座は科目名ではなく科目IDで指定する。任意の `memo` は1,000文字以内。支出と収入では200文字以内の `counterparty` を指定でき、仕訳のメモに記録される。

## レスポンス

成功時は `200` で `transactionId`、`date`、`debit`、`credit`、`amount`、`memo`、`source` を返す。通常取引の ID は、取引日の月ごとに `TRN-YYMMNNNN` で採番する。

| HTTP | 意味 |
|---|---|
| `400` | 入力値または科目の指定を確認する。 |
| `401`、`403` | ID トークンまたは登録権限を確認する。 |
| `405` | 登録先は POST のみ受け付ける。 |
| `409` | 連携先が異なるか、同じ操作IDが別の内容で使われた。 |
| `413`、`415` | 本文が32 KiBを超えているか、JSON 以外で送信された。 |
| `503` | 登録結果を確定できなかった。同じ操作IDと入力内容で再試行する。 |

仕訳行の追加、採番の予約、再送の照合に使う操作IDを Google Sheets の一回の更新で確定する。再送で同じ操作IDと内容が確認できた場合は、保存済みの取引IDを返す。Google Sheets の開発者メタデータは仕訳一件につき二つ使う。[Google Sheets のバッチ更新](https://developers.google.com/workspace/sheets/api/guides/batch) · [開発者メタデータ](https://developers.google.com/workspace/sheets/api/guides/metadata)

## 取引の修正

既存の連携先で「取引を修正」を使う場合は、スプレッドシートに設定した Apps Script の `Code.gs` を [最新版](../../bot/src/main/resources/apps-script/Code.gs) に更新してからシートを開き直す。

登録と同じ POST 先を使う。`spreadsheetId` と `transactionId` に加え、`action` を指定する。

| `action` | 追加項目 | 結果 |
|---|---|---|
| `inspect` | なし | 現在の仕訳と確認用の `snapshot` を返す。 |
| `cancel` | `snapshot`、`operationId` | 仕訳を削除し、取引IDを返す。 |
| `correct` | `snapshot`、`operationId`、変更する項目 | 取引ID・日付を維持して仕訳を更新し、取引IDを返す。 |

訂正で指定できる項目は `amount`、`category`、`from`、`to`、`memo`。項目を省略すると元の値を使い、`memo` に空文字を送るとメモを削除する。対象が存在しない場合は `404`、確認時点から内容が変わった場合は `409` を返す。通信結果がわからない場合は同じ `operationId` と内容で再送する。
