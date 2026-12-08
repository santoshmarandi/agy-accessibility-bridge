#!/data/user/0/com.agy/files/usr/bin/bash
set -euo pipefail

PREFIX="${PREFIX:-/data/user/0/com.agy/files/usr}"
JAVA_BIN=""
for d in "$PREFIX/lib/jvm/java-17-openjdk/bin" "$PREFIX/lib/jvm/java-21-openjdk/bin" "$PREFIX/opt/openjdk-17/bin"; do
  if [ -x "$d/javac" ]; then
    JAVA_BIN="$d"
    break
  fi
done

if [ -n "$JAVA_BIN" ]; then
  export PATH="$JAVA_BIN:$PREFIX/bin:$PATH"
else
  export PATH="$PREFIX/bin:$PATH"
fi

ANDROID_JAR="${ANDROID_JAR:-$PREFIX/share/android-sdk/android-34/android.jar}"
if [ ! -f "$ANDROID_JAR" ]; then
  echo "Error: android.jar not found at $ANDROID_JAR" >&2
  exit 1
fi

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD_DIR="$ROOT_DIR/build"
DIST_DIR="$ROOT_DIR/dist"
KEYSTORE="${KEYSTORE:-$HOME/.config/agy-bridge-release.jks}"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/res" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$DIST_DIR"

echo "[1/5] Compiling resources with aapt2..."
aapt2 compile --dir "$ROOT_DIR/res" -o "$BUILD_DIR/res.zip"
aapt2 link \
  -o "$BUILD_DIR/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$ROOT_DIR/AndroidManifest.xml" \
  "$BUILD_DIR/res.zip" \
  --java "$BUILD_DIR/gen" \
  --auto-add-overlay

echo "[2/5] Compiling Java sources..."
JAVA_SRCS=$(find "$ROOT_DIR/src" "$BUILD_DIR/gen" -name "*.java")
javac -source 11 -target 11 -encoding UTF-8 -classpath "$ANDROID_JAR" -d "$BUILD_DIR/classes" $JAVA_SRCS

echo "[3/5] Converting bytecode to DEX with d8..."
CLASS_FILES=$(find "$BUILD_DIR/classes" -name "*.class")
d8 --release --min-api 26 --lib "$ANDROID_JAR" --output "$BUILD_DIR/dex" $CLASS_FILES

echo "[4/5] Packaging classes.dex into APK..."
python3 - <<PY
import zipfile
with zipfile.ZipFile("$BUILD_DIR/unsigned.apk", "a") as zf:
    zf.write("$BUILD_DIR/dex/classes.dex", "classes.dex", compress_type=zipfile.ZIP_DEFLATED)
PY

echo "[5/5] Signing release APK..."
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -alias agybridge \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass agybridge123 -keypass agybridge123 \
    -dname "CN=Agy Bridge, OU=Android, O=Antigravity, L=Local, ST=NA, C=US"
fi

OUT_APK="$DIST_DIR/agy-accessibility-bridge-v1.0.0.apk"
apksigner sign \
  --ks "$KEYSTORE" \
  --ks-key-alias agybridge \
  --ks-pass pass:agybridge123 \
  --key-pass pass:agybridge123 \
  --min-sdk-version 26 \
  --out "$OUT_APK" \
  "$BUILD_DIR/unsigned.apk"

apksigner verify --verbose "$OUT_APK"
ls -lh "$OUT_APK"
