# 開発エージェント向けガイド

このガイドはリポジトリ全体に適用する。プロジェクトの概要と開発環境の案内は `README.md` に記載する。

## GitHub 操作と帰属

- 対象リポジトリは `Yui-KitamuraLLC/KakeiBot`。push や投稿の前に、接続先と対象ブランチ、Issue、PR などを確認する。
- Codex による GitHub 操作には、原則として `Yui-KitamuraLLC` 所有の GitHub App `YuiKitamuraLLCWithCodex` の `KakeiBot` 用インストールアクセストークンを使う。App の書き込み権限は `KakeiBot` の Contents、Issues、Workflows、Actions に限る。必要な権限や bot 認証が使えない場合は、ユーザー本人の認証へ切り替えず、制約を報告する。
- 投稿後は実際の投稿者が `yuikitamurallcwithcodex[bot]` であることと、投稿先・内容を確認する。push 後は対象ブランチとコミットを確認して報告する。
- GitHub 上の操作主体と、Git コミットの Author / Committer は別に扱う。既存の著作者情報を維持し、帰属表記だけを理由に Git の `user.name` / `user.email` や既存履歴、過去の投稿を書き換えない。`Co-authored-by: codex <codex@openai.com>` や `Assisted by Codex` などの追記は不要。
- App の秘密鍵やトークンなどの認証情報はリポジトリ外で管理し、コミット、文書、投稿、ログに含めない。

## 作業ツリーと変更の確認

- 作業開始時にブランチと `git status --short` を確認し、既存の変更を把握する。依頼と無関係な変更や未追跡ファイルは保持する。
- ステージするファイルを明示し、コミット前に対象の差分と不要な生成物・ローカル設定の混入を確認する。コミットメッセージは変更内容が伝わる短い日本語にする。
- コミット、push、GitHub への投稿は、その作業へのユーザーの指示または継続的な認可に従う。App の権限はその作業への認可と別に扱う。`reset --hard`、未追跡ファイルの一括削除、force push には個別の認可が必要。
- 変更に応じた確認を行う。文書変更では内容・参照先・差分を確認し、コード変更では対象のテストやビルドを実行する。実施できなかった確認は作業結果に明記する。
