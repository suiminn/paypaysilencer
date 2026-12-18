# PayPay Silencer

PayPay アプリ（`jp.ne.paypay.android.app`）の決済完了音を消す Xposed モジュールです。
バイブレーションはそのまま残ります。

## 動作確認済み

- PayPay 5.77.2

## 注意事項

- root / Xposed 環境で決済アプリを動かすことになります。PayPay 側の改ざん検知や不正利用対策により、
  アカウントが制限されるなどのリスクがないとは言えません。自己責任で使ってください。
- 動作確認済み以外のバージョンでは、更新後に効かなくなったり挙動が変わったりする可能性があります。
  問題があれば LSPosed でモジュールを無効化してください。
- 決済の処理には触れず、パーミッションも要求しません。

## 使い方

1. [Releases](https://github.com/suiminn/paypaysilencer/releases) から `PayPaySilencer.apk` を入れる
2. LSPosed でモジュールを有効にし、スコープに PayPay を選ぶ（既定で選ばれます）
3. PayPay を強制停止して起動し直す

うまく消音できないときは LSPosed のログを見てください。モジュールは `[PayPaySilencer]` タグでログを出し、
決済音を検出して消音したときは初回だけ `payment feedback detected; muting MediaPlayer` と記録します。

## 仕組み

決済音は `SystemServicePaymentCompletionSensoryFeedbackProvider`（難読化後の名前はバージョンごとに変わる）が
`MediaPlayer` で鳴らしています。難読化名に頼らないよう、コールスタック上のクラスに付いている
Kotlin の `@DebugMetadata` に元のソース名が含まれているかで、決済音の呼び出しかどうかを判定します。

- 決済音の呼び出しと判定した `MediaPlayer` は音量 0 で再生させる（完了コールバックなどはそのまま動く）
- オーディオフォーカスは `AudioFocusRequest` 版・旧 `OnAudioFocusChangeListener` 版のどちらも、
  取得したことにして実際には取らない（再生中の音楽は止まらない）
- 決済音の再生時にアプリが音量を変える `setStreamVolume`（ストリームの種類を問わず）は実行せず、
  `MediaPlayer#setVolume` / `playerSetVolume` は音量を 0 に書き換える
  （`setVolume` の要求値は記録しておき、`reset()` で戻す）
- 同じ `MediaPlayer` が `reset()` で別の音に使い回されたときは、消音を解除してアプリが要求していた音量に戻す

## 署名の確認

リリース APK は、保護された GitHub Actions Environment `release` の署名鍵で署名されます
（v1.0 の証明書は `CN=suiminn`）。

- 証明書 SHA-256: `eaa526f121ccbb643cd746da6b62c0f0298b9b1ee9263ddc4d6a9ca2ccbcae82`

手元で確認するには次のコマンドを実行してください。

```bash
apksigner verify --print-certs PayPaySilencer.apk
```

リリースにはビルド来歴の証明（GitHub Artifact Attestations）も付きます。GitHub CLI で確認できます。

```bash
gh attestation verify PayPaySilencer.apk --repo suiminn/paypaysilencer
```

## ビルド

Gradle は使わず、Android SDK の build-tools だけでビルドします。
JDK 11 以上（`javac`、CI では 17 を使用）、`zip`、Android SDK（build-tools と platform）が必要です。

```bash
export ANDROID_HOME=/path/to/android-sdk   # Linux など既定の場所にない場合
./build.sh
```

`PayPaySilencer.apk` ができます。SDK の場所、署名鍵、バージョンなどは環境変数で変えられます（`build.sh` の先頭を参照）。
`ANDROID_HOME` の既定は macOS の `~/Library/Android/sdk` です。

GitHub Actions では次のように動きます。

- タグ以外のビルド（main / PR / 手動）: 使い捨て鍵で署名し、成果物としてアップロードするだけ。本番の署名鍵は参照しません
  （`versionCode` はコミット数、`versionName` は `dev-<sha>`）
- タグ `vX.Y.Z` の push: Environment `release` でビルドし、署名を検証してからリリースを作成します。
  署名のシークレットは Repository secret ではなく Environment `release` に置いてください
  （`SIGNING_KEYSTORE_BASE64` / `SIGNING_KEYSTORE_PASSWORD` / `SIGNING_KEY_ALIAS` / `SIGNING_KEY_PASSWORD`）
  - `versionCode` は `major * 1000000 + minor * 1000 + patch`、`versionName` はタグから `v` を除いたもの
  - 署名証明書の SHA-256 が上記の値と一致しなければリリースを中止します
- 使用している GitHub Actions はコミット SHA で固定しています

リリースするときは `vMAJOR.MINOR.PATCH` 形式（例: `v1.0.1`）のタグを使ってください。
旧形式の `v1.0` は今後の自動リリースの対象外です。ビルド来歴の証明（Artifact Attestations）は次のリリースから付きます。
