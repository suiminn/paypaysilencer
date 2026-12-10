# PayPay Silencer

PayPay アプリ（`jp.ne.paypay.android.app`）の決済完了音を消す Xposed モジュールです。
バイブレーションはそのまま残ります。

## 動作確認済み

- PayPay 5.77.2

## 使い方

1. [Releases](https://github.com/suiminn/paypaysilencer/releases) から `PayPaySilencer.apk` を入れる
2. LSPosed でモジュールを有効にし、スコープに PayPay を選ぶ（既定で選ばれます）
3. PayPay を強制停止して起動し直す

## 仕組み

決済音は `SystemServicePaymentCompletionSensoryFeedbackProvider`（難読化後の名前はバージョンごとに変わる）が
`MediaPlayer` で鳴らしています。難読化名に頼らないよう、コールスタック上のクラスに付いている
Kotlin の `@DebugMetadata` に元のソース名が含まれているかで、決済音の呼び出しかどうかを判定します。

- 決済音の `MediaPlayer` は音量 0 で再生させる（完了コールバックなどはそのまま動く）
- オーディオフォーカスは取得したことにして実際には取らない（再生中の音楽は止まらない）
- 再生時にアプリがメディア音量を書き換える処理をスキップする

## ビルド

Gradle は使わず、Android SDK の build-tools だけでビルドします。

```bash
./build.sh
```

`PayPaySilencer.apk` ができます。SDK の場所、署名鍵、バージョンなどは環境変数で変えられます（`build.sh` の先頭を参照）。
