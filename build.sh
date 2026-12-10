#!/bin/bash
# PayPaySilencer を Gradle なしでビルドする
#
# 環境変数（すべて省略可）:
#   ANDROID_HOME         Android SDK の場所（既定: ~/Library/Android/sdk）
#   BUILD_TOOLS_VERSION  使う build-tools（既定: 入っている中で最新）
#   PLATFORM             使う platform（例: android-35。既定: 入っている中で最新）
#   KEYSTORE             署名用キーストア（既定: ~/.android/debug.keystore）
#   KEY_ALIAS            キーの別名（既定: キーストア内の最初のキー）
#   KS_PASS / KEY_PASS   キーストア / キーのパスワード（既定: android）
#   VERSION_CODE         APK の versionCode（既定: 1）
#   VERSION_NAME         APK の versionName（既定: 1.0）
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/${BUILD_TOOLS_VERSION:-$(ls "$SDK/build-tools" | sort -V | tail -1)}"
PLAT="$SDK/platforms/${PLATFORM:-$(ls "$SDK/platforms" | sort -V | tail -1)}/android.jar"
KEYSTORE="${KEYSTORE:-$HOME/.android/debug.keystore}"
KS_PASS="${KS_PASS:-android}"
KEY_PASS="${KEY_PASS:-$KS_PASS}"
VERSION_CODE="${VERSION_CODE:-1}"
VERSION_NAME="${VERSION_NAME:-1.0}"
echo "build-tools: $BT"
echo "platform:    $PLAT"
echo "version:     $VERSION_NAME ($VERSION_CODE)"

rm -rf build && mkdir -p build/{classes,stubs,dex,res}

javac --release 11 -d build/stubs $(find stubs -name '*.java')
javac --release 11 -cp "$PLAT:build/stubs" -d build/classes $(find src -name '*.java')
"$BT/d8" --release --min-api 26 --lib "$PLAT" --classpath build/stubs --output build/dex $(find build/classes -name '*.class')

"$BT/aapt2" compile --dir res -o build/res/res.zip
"$BT/aapt2" link -I "$PLAT" --manifest AndroidManifest.xml \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" -A assets -o build/unsigned.apk build/res/res.zip
(cd build/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk

SIGN_ARGS=(--v1-signing-enabled false --v4-signing-enabled false --ks "$KEYSTORE" --ks-pass "env:KS_PASS" --key-pass "env:KEY_PASS")
if [ -n "${KEY_ALIAS:-}" ]; then SIGN_ARGS+=(--ks-key-alias "$KEY_ALIAS"); fi
KS_PASS="$KS_PASS" KEY_PASS="$KEY_PASS" "$BT/apksigner" sign "${SIGN_ARGS[@]}" --out PayPaySilencer.apk build/aligned.apk
echo "built: $(pwd)/PayPaySilencer.apk"
