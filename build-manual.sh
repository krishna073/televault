#!/usr/bin/env bash
# Manual TELEVAULT build (no Gradle). Usage: ./build-manual.sh <versionName> <versionCode>
set -euo pipefail
VER="${1:?versionName}"; CODE="${2:?versionCode}"
ROOT="$HOME/workspace/televault"
export PATH="$HOME/workspace/jdk17/bin:$PATH"
BT="$HOME/workspace/android-sdk/build-tools/34.0.0"
AJAR="$HOME/workspace/android-sdk/platforms/android-34/android.jar"
BUILD="$ROOT/.build/build${CODE}"
OUT="$HOME/workspace/your_files/televault/TeleVault-${VER}.apk"
rm -rf "$BUILD"; mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen" "$(dirname "$OUT")"

# TDLib classes + arm64 native lib from the verified AAR
mkdir -p "$BUILD/aar"
(cd "$BUILD/aar" && unzip -o -q "$ROOT/libs/core-0.1.7.aar" classes.jar 'jni/arm64-v8a/libtdjni.so')

sed "s|<manifest |<manifest package=\"com.krishna073.televault\" android:versionCode=\"${CODE}\" android:versionName=\"${VER}\" |" \
  "$ROOT/app/src/main/AndroidManifest.xml" > "$BUILD/AndroidManifest.xml"
grep -q 'uses-sdk' "$BUILD/AndroidManifest.xml" || { echo "FATAL: uses-sdk missing"; exit 1; }

"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$BUILD/res.zip"
"$BT/aapt2" link -o "$BUILD/unsigned.apk" -I "$AJAR" \
  --manifest "$BUILD/AndroidManifest.xml" \
  --min-sdk-version 24 --target-sdk-version 34 \
  --version-code "$CODE" --version-name "$VER" \
  --java "$BUILD/gen" "$BUILD/res.zip"

find "$ROOT/app/src/main/java" -name '*.java' > "$BUILD/sources.txt"
echo "$BUILD/gen/com/krishna073/televault/R.java" >> "$BUILD/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -cp "$AJAR:$BUILD/aar/classes.jar" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

# Dex app classes + TDLib classes (extract tdlib classes into the class tree)
(cd "$BUILD/classes" && unzip -o -q "$BUILD/aar/classes.jar")
"$BT/d8" --lib "$AJAR" --min-api 24 --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class') 2>"$BUILD/d8.log" || { tail -20 "$BUILD/d8.log"; exit 1; }

mkdir -p "$BUILD/apkroot/lib/arm64-v8a"
cp "$BUILD/aar/jni/arm64-v8a/libtdjni.so" "$BUILD/apkroot/lib/arm64-v8a/"
(cd "$BUILD/dex" && zip -q "$BUILD/unsigned.apk" classes*.dex)
(cd "$BUILD/apkroot" && zip -q -0 "$BUILD/unsigned.apk" lib/arm64-v8a/libtdjni.so)
"$BT/zipalign" -p -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

PASS=$(cat "$ROOT/signing/pass.txt")
"$BT/apksigner" sign --ks "$ROOT/signing/televault.keystore" \
  --ks-pass "pass:$PASS" --key-pass "pass:$PASS" --ks-key-alias televault \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --v4-signing-enabled false --out "$OUT" "$BUILD/aligned.apk"

echo "=== badging ==="
"$BT/aapt2" dump badging "$OUT" | sed -n '1,8p'
"$BT/aapt2" dump badging "$OUT" | grep -q "^sdkVersion:'24'" || { echo "FATAL sdkVersion"; exit 1; }
"$BT/aapt2" dump badging "$OUT" | grep -q "^targetSdkVersion:'34'" || { echo "FATAL targetSdk"; exit 1; }
"$BT/apksigner" verify --verbose "$OUT" | grep -E 'Verifies|scheme'
echo "=== apk contents ==="
unzip -l "$OUT"
ls -l "$OUT"; sha256sum "$OUT"
