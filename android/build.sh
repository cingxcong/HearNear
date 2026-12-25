#!/bin/sh
# Build HearNear.apk without Gradle or Android Studio.
#
# Needs: javac/java (JDK 17+), keytool, zip, aapt2, d8, apksigner and an
# android.jar (API 26+; this project targets 34 and was built against API 35).
#
# Usage:
#   ANDROID_JAR=/path/to/android.jar ./android/build.sh
#   OUT=/somewhere/HearNear.apk ANDROID_JAR=... ./android/build.sh
#
# In Termux: pkg install openjdk-21 aapt2 d8 apksigner zip
# and put android.jar somewhere, e.g. ~/android.jar.

set -eu

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
BUILD="$HERE/build"
ANDROID_JAR="${ANDROID_JAR:-${PREFIX:-/usr}/tmp/android-platform/android.jar}"
OUT="${OUT:-$ROOT/HearNear.apk}"
KEYSTORE="${KEYSTORE:-$HERE/hearnear-dev.jks}"
KS_PASS="${KS_PASS:-hearnear}"
KS_KEY_PASS="${KS_KEY_PASS:-$KS_PASS}"
KS_ALIAS="${KS_ALIAS:-hearnear}"
VERSION_NAME="${VERSION_NAME:-1.3.0}"
VERSION_CODE="${VERSION_CODE:-4}"
MIN_SDK="26"
TARGET_SDK="34"

say() { printf '\n== %s ==\n' "$*"; }

for tool in javac java keytool zip aapt2 d8 apksigner; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "Missing build tool: $tool" >&2
        exit 1
    fi
done
if [ ! -f "$ANDROID_JAR" ]; then
    echo "android.jar not found at: $ANDROID_JAR (set ANDROID_JAR=...)" >&2
    exit 1
fi

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

say "Compiling resources (aapt2)"
aapt2 compile --dir "$HERE/res" -o "$BUILD/res.zip"

say "Linking manifest and resources (aapt2)"
aapt2 link \
    -o "$BUILD/unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$HERE/AndroidManifest.xml" \
    --java "$BUILD/gen" \
    --min-sdk-version "$MIN_SDK" \
    --target-sdk-version "$TARGET_SDK" \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME" \
    "$BUILD/res.zip"

say "Compiling Java (javac)"
find "$HERE/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac \
    -encoding UTF-8 \
    -source 8 -target 8 \
    -Xlint:-options \
    -bootclasspath "$ANDROID_JAR" \
    -d "$BUILD/classes" \
    @"$BUILD/sources.txt"

say "Dexing (d8)"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
d8 \
    --lib "$ANDROID_JAR" \
    --min-api "$MIN_SDK" \
    --output "$BUILD/dex" \
    @"$BUILD/classes.txt"

say "Packaging APK"
(
    cd "$BUILD/dex"
    zip -q -j "$BUILD/unsigned.apk" classes*.dex
)

if [ ! -f "$KEYSTORE" ]; then
    say "Creating a local signing key (dev key, keep it for future updates)"
    keytool -genkeypair -noprompt \
        -keystore "$KEYSTORE" -storetype PKCS12 \
        -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$KS_PASS" -keypass "$KS_KEY_PASS" \
        -dname "CN=HearNear, OU=Personal, O=HearNear, L=Local, ST=Local, C=IN"
fi

say "Signing (apksigner)"
mkdir -p "$(dirname "$OUT")"
apksigner sign \
    --ks "$KEYSTORE" --ks-key-alias "$KS_ALIAS" \
    --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_KEY_PASS" \
    --out "$OUT" "$BUILD/unsigned.apk"
rm -f "$OUT.idsig"

say "Verifying signature"
apksigner verify --verbose "$OUT"

if command -v aapt2 >/dev/null 2>&1; then
    say "APK summary"
    aapt2 dump badging "$OUT" | head -8
fi

echo
echo "Built: $OUT"
ls -lh "$OUT"
