# さくらVPS の既存 Nginx で仕訳 API を中継する

スプレッドシートの登録操作を Apps Script から HTTPS で送り、Java Bot の共通仕訳登録処理で確定する。Nginx が外部からの HTTPS を受け、同じ VPS のループバックに転送する。

`Apps Script → HTTPS :443 → Nginx → 127.0.0.1:18765 → 共通仕訳登録処理 → Google Sheets`

公開 URL は `https://133.167.65.231/product/kkbot/v1/api`。Bot の待受ポート `18765` は仮の値。実装時に実際の待受ポートに合わせる。VPS の起動・配備は [Bot の運用手順](../root/bot-operations.md#さくらvps) を参照。

## 1. 既存の 80 番と 443 番を確認する

標準ホスト名での発行は `vs.sakura.ne.jp` の共有発行上限に達したため、この構成では IPv4 用の証明書を発行する。Let’s Encrypt は IPv4 の発行枠をアドレス単位で数える。 [Let’s Encrypt の発行上限](https://letsencrypt.org/docs/rate-limits/#new-certificates-per-registered-domain)

VPS 上で実行する。

```sh
sudo ss -ltnp '( sport = :80 or sport = :443 or sport = :18765 )'
sudo systemctl status nginx --no-pager
sudo nginx -T 2>&1 | grep -nE '(^# configuration file |listen .*443|default_server|server_name|ssl_certificate[[:space:]])'
```

- Nginx が 80 番と 443 番を受けていること、`conf.d/kkbot.conf` が設定対象であることを確認する。
- 443 番の IPv4 側に明示的な `default_server` がないことを確認する。追加する設定は、SNI を送らない IPv4 接続の証明書選択を変える。作業前に `https://osm.yui.eng.pro/` の応答を控える。
- 2026-12-02 の反映前の外部確認では、IPv4 の80番は `200`、`osm.yui.eng.pro` の HTTPS は TLS 検証を通過して `502` を返した。

[Nginx のコマンドラインオプション](https://nginx.org/en/docs/switches.html) · [Nginx の HTTPS 設定](https://nginx.org/en/docs/http/configuring_https_servers.html)

## 2. Bot の待受と認証を準備する

- Bot の仕訳 API を `127.0.0.1:18765` にバインドする。同じパスで `POST` を受け、認証と登録権限を確認してから、Discord と共通の仕訳登録処理を呼ぶ。保存が確定したら取引IDを返す。
- リクエストには登録操作ごとの操作IDを含める。同じ操作の再送では同じIDを使い、保存済みなら同じ取引IDを返す。Google 側の呼び出しには `UrlFetchApp` を使い、TLS 証明書の検証を有効にする。
- シート編集者はシートに紐づく Apps Script も編集できる。共用の書き込み資格情報は、セル、紐づくスクリプト、スクリプトプロパティに置かない。呼び出し元の認証と利用者の認可を固め、認証なしの要求で仕訳が作成されないことをローカルで確かめてからプロキシを有効にする。

[Apps Script の UrlFetchApp](https://developers.google.com/apps-script/reference/url-fetch/url-fetch-app) · [シートに紐づく Apps Script の編集権限](https://developers.google.com/apps-script/guides/bound#access_to_bound_scripts)

## 3. IPv4 証明書を取得する

既存の `/etc/nginx/conf.d/kkbot.conf` がある場合は、読み込み対象外にバックアップしてから [IPv4 用 kkbot.conf](kkbot.conf) に差し替える。初期状態では80番のチャレンジ用ブロックが有効になる。

```sh
sudo install -d -m 0755 /var/www/letsencrypt/.well-known/acme-challenge
sudo nginx -t && sudo systemctl reload nginx
certbot --version
```

Certbot 5.4 以降を使う。80番で ACME チャレンジ用のファイルを配信できる状態にして、IPv4 用の短期証明書を発行する。

```sh
sudo certbot certonly --webroot -w /var/www/letsencrypt \
  --preferred-profile shortlived --ip-address 133.167.65.231 \
  --cert-name 133.167.65.231 \
  --deploy-hook 'nginx -t && systemctl reload nginx'
```

証明書の有効期間は160時間。Certbot の自動更新ジョブが動いていることを確認し、`sudo certbot renew --cert-name 133.167.65.231 --dry-run` で更新経路を試す。更新後に deploy hook が Nginx を再読み込みする。 [IP アドレス証明書の発行手順](https://letsencrypt.org/2026/03/11/shorter-certs-certbot)

## 4. 反映と確認

証明書と認証付きの Bot API を準備したら、`kkbot.conf` の443番ブロックを有効にする。Nginx は `/product/kkbot/v1/api` をそのまま Bot に渡す。ログ形式に認証ヘッダーや本文を含めず、認証情報や仕訳内容は URL のクエリに入れない。 [Nginx の proxy_pass リファレンス](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_pass)

VPS 上で設定テストが成功したときだけ再読み込みする。

```sh
sudo nginx -t && sudo systemctl reload nginx
```

外部端末から TLS 証明書と API の応答を確認する。以下では認証情報や実際の取引データを送らない。

```sh
url="https://133.167.65.231/product/kkbot/v1/api"
curl -sS --max-time 10 -o /dev/null -w '%{http_code}\n' "$url"
curl -sS --max-time 10 -o /dev/null -w '%{http_code}\n' \
  -H 'Content-Type: application/json' --data '{}' "$url"
```

1. `GET` は `405`、認証なしの `POST` は `401` または `403` で、仕訳が増えないことを確認する。`502` なら Bot のループバック待受、`404` なら Nginx の仮想ホスト・パスと Bot のルーティングを確認する。
2. `https://osm.yui.eng.pro/` が反映前と同じ証明書と応答を返すことを確認する。VPS 上の `ss` で Bot のポートが `127.0.0.1` にだけバインドされていることを確認する。
3. テスト用スプレッドシートに接続した Bot で、Apps Script から認証付きの登録を行う。取引IDが返り、同じ操作IDを再送しても同じ取引IDが返って仕訳が増えないことを確認する。

## 5. 切り戻し

HTTPS の公開だけを戻す場合は `kkbot.conf` の443番ブロックを無効にする。元の設定全体に戻す場合は、作業時に退避した `kkbot.conf` を復元する。初回配置でバックアップがない場合は、`kkbot.conf` を読み込み対象外に移す。

```sh
sudo nginx -t && sudo systemctl reload nginx
```

既存サイトの応答が元に戻り、仕訳 API の転送が解除されたことを確認する。
