#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_DIR="$ROOT_DIR/app"
BUILD_DIR="$APP_DIR/build/standalone"
SDK_ROOT="${ANDROID_SDK_ROOT:-/tmp/notify-android-sdk}"
if [[ ! -d "$SDK_ROOT/platforms" ]]; then
    SDK_ROOT="/home/ubuntu/Android/Sdk"
fi
RELEASE_DIR="$ROOT_DIR/releases/v1.0"
OUT_APK="$ROOT_DIR/Unique-Select-Voice-Recorder-v1.0.apk"
RELEASE_APK="$RELEASE_DIR/Unique-Select-Voice-Recorder-v1.0.apk"
KEYSTORE="$BUILD_DIR/voicerecorder-debug.jks"

find_tool() {
    local name="$1"
    find "$SDK_ROOT/build-tools" -type f -name "$name" -print 2>/dev/null | sort -V | tail -n 1
}

AAPT2="${AAPT2:-$(find_tool aapt2)}"
D8="${D8:-$(find_tool d8)}"
ZIPALIGN="${ZIPALIGN:-$(find_tool zipalign)}"
APKSIGNER="${APKSIGNER:-$(find_tool apksigner)}"
ANDROID_JAR="${ANDROID_JAR:-$(find "$SDK_ROOT/platforms" -name android.jar -print 2>/dev/null | sort -V | tail -n 1)}"

for tool in "$AAPT2" "$D8" "$ZIPALIGN" "$APKSIGNER" "$ANDROID_JAR"; do
    if [[ -z "$tool" || ! -e "$tool" ]]; then
        echo "Android standalone build tool not found: $tool" >&2
        exit 1
    fi
done

mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$RELEASE_DIR"
rm -f "$BUILD_DIR/compiled_res.zip" "$BUILD_DIR/unaligned.apk" "$BUILD_DIR/aligned.apk" "$BUILD_DIR/dex/classes.dex" "$OUT_APK" "$RELEASE_APK"

"$AAPT2" compile --dir "$APP_DIR/src/main/res" -o "$BUILD_DIR/compiled_res.zip"
"$AAPT2" link -I "$ANDROID_JAR" "$BUILD_DIR/compiled_res.zip" \
    --manifest "$APP_DIR/src/main/AndroidManifest.xml" \
    -o "$BUILD_DIR/unaligned.apk" \
    --java "$BUILD_DIR/gen" \
    -A "$APP_DIR/src/main/assets" \
    --auto-add-overlay

mapfile -t JAVA_SOURCES < <(find "$APP_DIR/src/main/java/com/uniqueselect/voicerecorder" -maxdepth 1 -type f -name '*.java' -print | sort)
javac -source 8 -target 8 -encoding UTF-8 -cp "$ANDROID_JAR:$BUILD_DIR/gen" \
    -d "$BUILD_DIR/classes" "${JAVA_SOURCES[@]}" "$BUILD_DIR/gen/com/uniqueselect/voicerecorder/R.java"
mapfile -t CLASS_FILES < <(find "$BUILD_DIR/classes" -type f -name '*.class' -print)
"$D8" --lib "$ANDROID_JAR" --output "$BUILD_DIR/dex" --min-api 19 "${CLASS_FILES[@]}"

(cd "$BUILD_DIR/dex" && zip -u "$BUILD_DIR/unaligned.apk" classes.dex)
"$ZIPALIGN" -p -f 4 "$BUILD_DIR/unaligned.apk" "$BUILD_DIR/aligned.apk"

if [[ ! -f "$KEYSTORE" ]]; then
    keytool -genkeypair -noprompt -keystore "$KEYSTORE" -alias voicerecorder-debug \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass android -keypass android \
        -dname "CN=Unique Select Voice Recorder Debug, OU=Unique Select, O=Unique Select, L=Global, ST=Global, C=US"
fi

"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
    --ks-key-alias voicerecorder-debug --out "$OUT_APK" "$BUILD_DIR/aligned.apk"
cp -f "$OUT_APK" "$RELEASE_APK"
cp -f "${OUT_APK}.idsig" "${RELEASE_APK}.idsig" 2>/dev/null || true
(cd "$RELEASE_DIR" && sha256sum Unique-Select-Voice-Recorder-v1.0.apk > SHA256SUMS.txt)

"$APKSIGNER" verify --verbose "$OUT_APK"
echo "APK ready: $OUT_APK"
echo "Release copy: $RELEASE_APK"
