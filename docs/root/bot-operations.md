# Bot の起動と配備

## IntelliJ IDEA とローカル起動

IntelliJ IDEA の **Open** で [`bot/pom.xml`](../../bot/pom.xml) を選び、プロジェクト SDK と Maven Runner に JDK 21 を指定する。起動クラスは `pro.eng.yui.app.kakeibot.BotMain`。IDEA の実行構成に以下の環境変数を設定する。認証情報を含む構成は個人のローカル設定に保存する。

| 環境変数 | 用途 |
|---|---|
| `KAKEIBOT_DISCORD_APPLICATION_ID` | 家計ぼっとの Discord Application ID。 |
| `KAKEIBOT_DISCORD_TOKEN` | 同じ Discord アプリの Bot トークン。 |
| `KAKEIBOT_ADMIN_USER_ID` | `/kakei config` を利用できる管理者の Discord ユーザー ID。 |
| `KAKEIBOT_ALLOWED_USER_IDS` | 管理者以外の初期許可ユーザー ID のカンマ区切り。利用者設定を保存するまではこの値を使う。保存後は Bot の利用者設定を使う。 |
| `KAKEIBOT_GOOGLE_CREDENTIALS_FILE` | Google サービスアカウントの JSON キーへの絶対パス。スプレッドシート連携を使う場合に設定する。 |

Windows ではリポジトリの `bot` ディレクトリで次を実行する。`JAVA_HOME` は使用する JDK 21 を指す。Linux では `sh ./mvnw verify` を使う。

```powershell
.\mvnw.cmd verify
java -jar target/kakeibot.jar --print-commands
java -jar target/kakeibot.jar
```

`--print-commands` で認証情報を使わずに [コマンド定義](commands.md) の JSON を確認できる。Discord の登録だけを先に行う場合は `java -jar target/kakeibot.jar --register-commands` を実行する。このモードに必要なのは Application ID と Bot トークン。グローバルの `/kakei` だけを作成または更新し、API で登録結果を取得する。クライアントへの反映は Discord から別途確認する。

通常起動では Discord Gateway に接続し、グローバル登録の確認まで終えると `BOT_READY kakeibot` を出力する。スプレッドシートの設定結果や各コマンドの応答は、操作したチャンネルに表示する。

通常起動の前に Discord Developer Portal の対象アプリの **Bot** 設定で **Message Content Intent** を有効にする。画像添付を検出して「支出記帳開始」を返信するには、管理者が `/kakei config receipt:#チャンネル` で受付先を設定する。対象チャンネルで Bot にチャンネルの閲覧、メッセージ履歴の読み取り、メッセージの送信を許可する。[Discord の Gateway Intents](https://docs.discord.com/developers/events/gateway#message-content-intent)

## 支払・入金予定と期限通知

予定、支払状態、通知済みの記録は、連携先の `支払・入金予定` タブに保存する。旧版の `plans.json` がある場合は、このタブを初めて作る際に予定を移行する。移行先と完了状態は `plan-sheet-migration` に記録する。連携先を変更すると、そのスプレッドシートの予定を使う。

期限通知の設定は状態ディレクトリ（ローカルでは `.kakeibot`、VPS では `/var/lib/kakeibot`）の `plan-alerts.json` に保存する。予定の移行または設定の保存までは、旧版の `plans.json` にある設定を読む。別のホストに移行するときは状態ディレクトリも引き継ぐ。

期限通知の初期設定は無効。サーバー内で `/kakei config section:alerts` を開き、Bot が投稿できるテキストチャンネルと、そのチャンネルを閲覧できる利用許可済みユーザーを指定する。通常はおよそ 1 分ごとに通知条件を確認する。投稿に失敗した予定は次回以降に再試行する。[予定と期限通知の操作](commands.md#支払入金の予定)

## Google スプレッドシート連携

1. Google Cloud プロジェクトで [Google Sheets API](https://console.cloud.google.com/apis/library/sheets.googleapis.com) を有効にし、Bot 専用のサービスアカウントと JSON キーを用意する。[Google の設定手順](https://developers.google.com/workspace/guides/create-credentials#service-account)を参照。
2. 連携先の Google スプレッドシートを、サービスアカウントのメールアドレスに「閲覧者」として共有する。ファイルの共有範囲は「制限付き」のままで利用できる。
3. JSON キーをリポジトリ外に配置し、`KAKEIBOT_GOOGLE_CREDENTIALS_FILE` に絶対パスを設定して Bot を起動する。VPS では `/etc/kakeibot.env` に設定し、キーを `root:kakeibot` 所有・モード `0640` にしてサービスから読み取れる場所に置く。
4. スプレッドシートに [指定のシート、見出し、保護範囲、既定科目](spreadsheet-layout.md) を設定する。
5. Discord の管理者アカウントで `/kakei config section:spreadsheet` を実行し、共有 URL または ID を入力する。Bot は[読み取り専用スコープ](https://developers.google.com/workspace/sheets/api/scopes)でタブと保護範囲を取得し、見出し行と帳票のラベルを照合する。すべて一致した場合に ID を保存する。既存の連携先を照合するには、同じ設定画面で保存済みの ID を再送信する。
6. Bot で初期化する場合は、サービスアカウントをファイルの「編集者」に変更し、構成差異の表示から「新しく始める」を選ぶ。Bot は不足しているタブを作成し、再照合が通った場合に連携先を保存する。「キャンセル」を選ぶと保存済みの設定を維持する。
7. Discord から科目を追加する場合も、サービスアカウントにファイルの編集権限が必要。Bot が作成したタブの保護にはサービスアカウントの編集権限が含まれる。手動で作成した科目マスタでは、保護領域の編集可能ユーザーにもサービスアカウントを加える。通常の照合と候補取得には読み取り専用スコープを使う。

連携先は Bot インスタンスごとに 1 件。保存先はローカルでは起動ディレクトリの `.kakeibot/spreadsheet-id`、VPS では systemd の `/var/lib/kakeibot/spreadsheet-id`。再起動や新リリースへの切り替え後も同じ設定を使う。

連携先の構成確認後、Bot は不足している「手順」タブを追加する。この操作にはサービスアカウントの編集権限が必要。シートからの登録を使う場合は、タブ内のコードとマニフェストを Apps Script に設定する。[仕訳登録 API の認証設定とリクエスト形式](sheets-api.md)

## さくらVPS

[`deployVps.yml`](../../.github/workflows/deployVps.yml) は ChatGPTviaDiscord と同じ名前の `VPS_HOST`、`VPS_USERNAME`、`VPS_PASSWORD`、`VPS_HOST_FINGERPRINT` を GitHub Actions Secrets から取得する。このリポジトリで利用できるように設定する。必要に応じて `VPS_SUDO_PASSWORD` を設定する。省略時は SSH パスワードを sudo に使う。SSH ポートはリポジトリ変数 `VPS_PORT` で指定し、省略時は 22。

初回のみ、VPS に Java 21 以上を用意し、`/usr/bin/java -version` で確認する。`/etc/kakeibot.env` を所有者 `root:root`・モード `0600` で作成し、上記の環境変数を `名前=値` の形式で設定する。Discord トークンはこのファイルで管理する。

VPS のデプロイ時に `/kakei view` の帳票画像に必要な日本語フォントを確認する。日本語フォントがない場合は、Debian・Ubuntu の `apt-get` で `fontconfig` と `fonts-noto-cjk` を導入する。

GitHub Actions の **Build and deploy KakeiBot to VPS** を `main` で手動実行し、モードを選ぶ。

- `register-commands` はグローバルコマンドを登録し、稼働中のサービスを再起動しない。
- `deploy` はチェックサムを照合し、`/opt/kakeibot` のリリースを切り替えて `kakeibot.service` を起動する。新しい起動の READY と登録結果を確認できなければ直前のリリースに戻す。

配備ログには、Discord の READY に加えて、保存済みの連携先に対する帳票準備の結果を表示する。連携先未設定の場合は、Discord のスプレッドシート設定を完了してから記帳する。

ビルドとコマンド定義の検証は PR と `main` への push でも実行する。VPS への転送と有効化は手動ワークフローで行う。
