#!/usr/bin/env bash
# 构建 DoubaoImeTweaks (com.ooxxcc.doubaoime) Xposed/Vector 模块 APK
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
if [ -f "$ROOT/.envs/config/build.env" ]; then
  # shellcheck disable=SC1091
  source "$ROOT/.envs/config/build.env"
fi

AOSP="${AOSP_PREBUILTS:?Set AOSP_PREBUILTS in environment or .envs/config/build.env}"
BT="${ANDROID_BUILD_TOOLS:?Set ANDROID_BUILD_TOOLS in environment or .envs/config/build.env}"
OUT="$ROOT/out"

ANDROID_JAR="$(ls "$AOSP"/sdk/*/public/android.jar | sort -V | tail -1)"
ZIPALIGN="$AOSP/build-tools/linux-x86/bin/zipalign"
AOSP_D8="$AOSP/cmdline-tools/tools/bin/d8"

command -v javac >/dev/null || { echo "javac missing"; exit 1; }
command -v keytool >/dev/null || { echo "keytool missing"; exit 1; }
for t in "$BT/aapt2" "$BT/apksigner" "$ZIPALIGN"; do
  [ -x "$t" ] || { echo "tool missing/not executable: $t"; exit 1; }
done
[ -f "$AOSP_D8" ] || { echo "aosp d8 missing: $AOSP_D8"; exit 1; }

mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/stubs-classes"
find "$OUT/classes" "$OUT/stubs-classes" -type f -delete

echo "== javac stubs"
find "$ROOT/stubs" -name '*.java' > "$OUT/stub-sources.txt"
javac --release 11 -classpath "$ANDROID_JAR" -d "$OUT/stubs-classes" @"$OUT/stub-sources.txt"
jar cf "$OUT/stubs.jar" -C "$OUT/stubs-classes" .

echo "== javac module"
find "$ROOT/src" -name '*.java' > "$OUT/sources.txt"
javac --release 11 -classpath "$ANDROID_JAR:$OUT/stubs.jar" -d "$OUT/classes" @"$OUT/sources.txt"
jar cf "$OUT/classes.jar" -C "$OUT/classes" .

echo "== d8"
sh "$AOSP_D8" --min-api 26 --output "$OUT/dex" "$OUT/classes.jar"

echo "== aapt2 compile + link"
"$BT/aapt2" compile --dir "$ROOT/res" -o "$OUT/res.zip"
"$BT/aapt2" link -I "$ANDROID_JAR" --manifest "$ROOT/AndroidManifest.xml" \
  --auto-add-overlay -R "$OUT/res.zip" -A "$ROOT/assets" -o "$OUT/base.apk"

echo "== inject classes.dex"
SAMI_LIBS_DIR="$ROOT/local_sami_libs/arm64-v8a"
SECOND=""
[ -f "$ROOT/local_sami_libs/vmsdk_classes3.dex" ] && SECOND="--second-dex $ROOT/local_sami_libs/vmsdk_classes3.dex"
THIRD=""
[ -f "$ROOT/local_sami_libs/ttnet_classes4.dex" ] && THIRD="--third-dex $ROOT/local_sami_libs/ttnet_classes4.dex"
FOURTH=""
[ -f "$ROOT/local_sami_libs/main_classes.dex" ] && FOURTH="--fourth-dex $ROOT/local_sami_libs/main_classes.dex"
FIFTH=""
[ -f "$ROOT/local_sami_libs/base_classes2.dex" ] && FIFTH="--fifth-dex $ROOT/local_sami_libs/base_classes2.dex"
if [ -f "$SAMI_LIBS_DIR/libaudioeffect.so" ]; then
  echo "== bundling local standalone SAMICore native libs from $SAMI_LIBS_DIR"
  python3 "$ROOT/inject_dex.py" "$OUT/base.apk" "$OUT/dex/classes.dex" --libs-dir "$SAMI_LIBS_DIR" $SECOND $THIRD $FOURTH $FIFTH
else
  python3 "$ROOT/inject_dex.py" "$OUT/base.apk" "$OUT/dex/classes.dex" $SECOND $THIRD $FOURTH $FIFTH
fi

echo "== zipalign + sign"
"$ZIPALIGN" -p -f 4 "$OUT/base.apk" "$OUT/aligned.apk"

if [ ! -f "$OUT/keystore.jks" ]; then
  if [ "${ALLOW_NEW_KEYSTORE:-0}" != "1" ]; then
    echo "ERROR: $OUT/keystore.jks missing. Refusing to silently generate a new key."
    echo "Restore keystore.jks from backup, or run: ALLOW_NEW_KEYSTORE=1 ./build.sh"
    exit 1
  fi
  echo "!! ALLOW_NEW_KEYSTORE=1: generating new keystore"
  keytool -genkeypair -keystore "$OUT/keystore.jks" -storepass android -keypass android \
    -alias module -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=DoubaoImeTweaks, O=Local, C=CN"
fi

"$BT/apksigner" sign --ks "$OUT/keystore.jks" --ks-key-alias module \
  --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/DoubaoImeTweaks.apk" "$OUT/aligned.apk"

"$BT/apksigner" verify --print-certs "$OUT/DoubaoImeTweaks.apk" | head -6
ls -lh "$OUT/DoubaoImeTweaks.apk"
