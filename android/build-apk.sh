#!/usr/bin/env bash
set -euo pipefail

# Builds a signed AriseNotes.apk using Android SDK command-line tools (zero Maven downloads).
ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="${BUILD_TOOLS:-$ANDROID_HOME/build-tools/35.0.0}"
ANDROID_JAR="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-35/android.jar}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_DIR="$SCRIPT_DIR/build"
KEYSTORE="${KEYSTORE:-$SCRIPT_DIR/debug.jks}"
KEY_ALIAS="${KEY_ALIAS:-arisenotes}"
KEY_PASS="${KEY_PASS:-arisenotes123}"
OUT_APK="${OUT_APK:-$SCRIPT_DIR/AriseNotes.apk}"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/res_compiled" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex"

"$BUILD_TOOLS/aapt2" compile --dir "$SCRIPT_DIR/res" -o "$BUILD_DIR/res_compiled/resources.zip"
"$BUILD_TOOLS/aapt2" link \
  -o "$BUILD_DIR/app-unaligned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$SCRIPT_DIR/AndroidManifest.xml" \
  --java "$BUILD_DIR/gen" \
  -A "$SCRIPT_DIR/assets" \
  "$BUILD_DIR/res_compiled/resources.zip"

javac --release 11 \
  -classpath "$ANDROID_JAR" \
  -d "$BUILD_DIR/classes" \
  "$BUILD_DIR/gen/com/quicknotes/app/R.java" \
  $(find "$SCRIPT_DIR/src" -name "*.java" | sort)

"$BUILD_TOOLS/d8" \
  --min-api 24 \
  --lib "$ANDROID_JAR" \
  --output "$BUILD_DIR/dex" \
  $(find "$BUILD_DIR/classes" -name "*.class")

python3 -c '
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "a", compression=zipfile.ZIP_DEFLATED) as zf:
    zf.write(sys.argv[2], "classes.dex")
' "$BUILD_DIR/app-unaligned.apk" "$BUILD_DIR/dex/classes.dex"

"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD_DIR/app-unaligned.apk" "$BUILD_DIR/app-aligned.apk"

if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storetype PKCS12 \
    -alias "$KEY_ALIAS" \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -storepass "$KEY_PASS" \
    -keypass "$KEY_PASS" \
    -dname "CN=Arise Notes, OU=App, O=Arise Notes, L=City, ST=State, C=US"
fi

"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KEY_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out "$OUT_APK" \
  "$BUILD_DIR/app-aligned.apk"

"$BUILD_TOOLS/apksigner" verify "$OUT_APK"
echo "Built and verified: $OUT_APK"
