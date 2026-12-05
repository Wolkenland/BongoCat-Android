#!/usr/bin/env bash
# 手工 Android 构建流程：aapt2 -> javac -> d8 -> 打包 -> zipalign -> apksigner
set -euo pipefail
export LC_ALL=C.UTF-8 LANG=C.UTF-8

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP="$ROOT/app"
TOOLS="$ROOT/tools"
BUILD="$ROOT/build"
OUT="$ROOT/out"
BT="/usr/lib/android-sdk/build-tools/29.0.3"
AJ="$TOOLS/android29.jar"
JAVA_HOME="${JAVA_HOME:-/root/android-build/jdk-17.0.20.1+1}"
export JAVA_HOME
JAVA="$JAVA_HOME/bin/java"
JAVAC="$JAVA_HOME/bin/javac"
AAPT2="$BT/aapt2"
ZIPALIGN="$BT/zipalign"
APKSIGNER="$BT/apksigner"

VERSION=1.0.118
APK_NAME="BongoCat手机版-$VERSION.apk"

echo "== 清理 =="
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$OUT"

echo "== aapt2 compile =="
"$AAPT2" compile --dir "$APP/res" -o "$BUILD/res.zip"

echo "== aapt2 link =="
"$AAPT2" link -o "$BUILD/base.apk" \
  -I "$AJ" \
  --manifest "$APP/AndroidManifest.xml" \
  -A "$APP/assets" \
  --java "$BUILD/gen" \
  --min-sdk-version 24 --target-sdk-version 33 \
  --version-code 119 --version-name "$VERSION" \
  "$BUILD/res.zip"

echo "== javac =="
find "$APP/src/main/java" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$AJ" -classpath "$AJ:$TOOLS/shizuku/api12.jar:$TOOLS/shizuku/provider12.jar:$TOOLS/shizuku/shared12.jar" \
  -d "$BUILD/classes" "@$BUILD/sources.txt"

echo "== d8 =="
"$JAVA" -cp "$TOOLS/r8.jar" com.android.tools.r8.D8 \
  --release --min-api 24 --lib "$AJ" \
  --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class') \
  "$TOOLS/shizuku/api12.jar" "$TOOLS/shizuku/provider12.jar" "$TOOLS/shizuku/shared12.jar"

echo "== pack =="
python3 "$ROOT/tools/package.py" "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/unsigned.apk"

echo "== zipalign =="
"$ZIPALIGN" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "== sign =="
KS="$TOOLS/bcm.jks"
if [ ! -f "$KS" ]; then
  echo "生成签名证书"
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KS" -alias bcm \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass bongocat -keypass bongocat \
    -dname "CN=BongoCat Mobile, OU=Personal, O=BongoCat, L=CN, ST=CN, C=CN" >/dev/null 2>&1
fi
"$APKSIGNER" sign --ks "$KS" --ks-key-alias bcm \
  --ks-pass pass:bongocat --key-pass pass:bongocat \
  --out "$OUT/$APK_NAME" "$BUILD/aligned.apk"

echo "== verify =="
"$APKSIGNER" verify --print-certs "$OUT/$APK_NAME" | head -8
ls -lh "$OUT/$APK_NAME"
echo "BUILD OK: $OUT/$APK_NAME"
