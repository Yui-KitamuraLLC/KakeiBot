# Bot の起動と配備

## IntelliJ IDEA とローカル起動

IntelliJ IDEA の **Open** で [`bot/pom.xml`](../../bot/pom.xml) を選び、プロジェクト SDK と Maven Runner に JDK 21 を指定する。起動クラスは `pro.eng.yui.kakeibot.BotMain`。IDEA の実行構成に以下の環境変数を設定する。認証情報を含む構成は個人のローカル設定に保存する。

| 環境変数 | 用途 |
|---|---|
| `KAKEIBOT_DISCORD_APPLICATION_ID` | 家計ぼっとの Discord Application ID。 |
| `KAKEIBOT_DISCORD_TOKEN` | 同じ Discord アプリの Bot トークン。 |
| `KAKEIBOT_ADMIN_USER_ID` | `/kakei config` を利用できる管理者の Discord ユーザー ID。 |
| `KAKEIBOT_ALLOWED_USER_IDS` | 管理者以外の許可ユーザー ID のカンマ区切り。省略時は管理者のみ。 |

Windows ではリポジトリの `bot` ディレクトリで次を実行する。`JAVA_HOME` は使用する JDK 21 を指す。Linux では `sh ./mvnw verify` を使う。

```powershell
.\mvnw.cmd verify
java -jar target/kakeibot.jar --print-commands
java -jar target/kakeibot.jar
```

`--print-commands` で認証情報を使わずに [コマンド定義](commands.md) の JSON を確認できる。Discord の登録だけを先に行う場合は `java -jar target/kakeibot.jar --register-commands` を実行する。このモードに必要なのは Application ID と Bot トークン。グローバルの `/kakei` だけを作成または更新し、API で登録結果を取得する。クライアントへの反映は Discord から別途確認する。

通常起動では Discord Gateway に接続し、グローバル登録の確認まで終えると `BOT_READY kakeibot` を出力する。許可された利用者には本人だけに見える準備中メッセージが返る。仕訳・予定の保存、設定画面、帳票は後続の実装で接続する。

## さくらVPS

[`deployVps.yml`](../../.github/workflows/deployVps.yml) は ChatGPTviaDiscord と同じ名前の `VPS_HOST`、`VPS_USERNAME`、`VPS_PASSWORD`、`VPS_HOST_FINGERPRINT` を GitHub Actions Secrets から取得する。このリポジトリで利用できるように設定する。必要に応じて `VPS_SUDO_PASSWORD` を設定する。省略時は SSH パスワードを sudo に使う。SSH ポートはリポジトリ変数 `VPS_PORT` で指定し、省略時は 22。

初回のみ、VPS に Java 21 以上を用意し、`/usr/bin/java -version` で確認する。`/etc/kakeibot.env` を所有者 `root:root`・モード `0600` で作成し、上記の環境変数を `名前=値` の形式で設定する。Discord トークンはこのファイルで管理する。

GitHub Actions の **Build and deploy KakeiBot to VPS** を `main` で手動実行し、モードを選ぶ。

- `register-commands` はグローバルコマンドを登録し、稼働中のサービスを再起動しない。
- `deploy` はチェックサムを照合し、`/opt/kakeibot` のリリースを切り替えて `kakeibot.service` を起動する。新しい起動の READY と登録結果を確認できなければ直前のリリースに戻す。

ビルドとコマンド定義の検証は PR と `main` への push でも実行する。VPS への転送と有効化は手動ワークフローで行う。
