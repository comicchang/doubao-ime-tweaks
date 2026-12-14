#!/usr/bin/env bash
# 从本地豆包输入法 APK（或已连接手机）提取 6 个独立 SAMICore 原生库到 local_sami_libs/arm64-v8a/
# 注意：local_sami_libs/ 已在 .gitignore 中永久忽略，绝不会进入 Git 开源仓库。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="$ROOT/local_sami_libs/arm64-v8a"
APK="${1:-}"

LIBS=(
  libc++_shared.so
  libttcrypto.so
  libttboringssl.so
  libiesapplogger.so
  libsscronet.so
  libquick.so
  libaudioeffect.so
)

if [ -z "$APK" ] || [ ! -f "$APK" ]; then
  echo "用法: $0 /path/to/doubao.apk"
  echo "示例: adb shell pm path com.bytedance.android.doubaoime 获取路径后 adb pull 下来再执行本脚本"
  exit 1
fi

mkdir -p "$DEST"
for lib in "${LIBS[@]}"; do
  echo "Extracting lib/arm64-v8a/$lib ..."
  unzip -o -j "$APK" "lib/arm64-v8a/$lib" -d "$DEST" >/dev/null
done

# classes3.dex：提供 com.bytedance.vmsdk.log.VLog / monitor.VmSdkMonitor（libquick JNI_OnLoad 依赖
# 的 FindClass 类），随包作为 classes2.dex 注入，供进程内自起 TTNet QUIC 引擎。
echo "Extracting classes3.dex (vmsdk VLog/VmSdkMonitor) ..."
unzip -o -j "$APK" "classes3.dex" -d "$DEST" >/dev/null
mv -f "$DEST/classes3.dex" "$DEST/vmsdk_classes3.dex"

# classes4.dex：提供 com.ttnet.org.chromium.net（TTNet cronet 引擎 Java 层，
# SAMICore inject 复用进程内 cronet engine 的前提），随包作为 classes3.dex 注入。
echo "Extracting classes4.dex (com.ttnet cronet engine) ..."
unzip -o -j "$APK" "classes4.dex" -d "$DEST" >/dev/null
mv -f "$DEST/classes4.dex" "$DEST/ttnet_classes4.dex"

# classes.dex（主 dex）：字节混淆基架（h7/ct0 等 com.ttnet 依赖类，
# engine 创建 NoClassDefFoundError 根因），随包作为 classes4.dex 注入。
echo "Extracting classes.dex (bytecode foundation h7/ct0) ..."
unzip -o -j "$APK" "classes.dex" -d "$DEST" >/dev/null
mv -f "$DEST/classes.dex" "$DEST/main_classes.dex"

# classes2.dex：字节混淆基架（lf/a 等），随包作为 classes5.dex 注入。
echo "Extracting classes2.dex (bytecode foundation lf) ..."
unzip -o -j "$APK" "classes2.dex" -d "$DEST" >/dev/null
mv -f "$DEST/classes2.dex" "$DEST/base_classes2.dex"

ls -lh "$DEST"
echo "完成：现在运行 ./build.sh 将自动把 6 个独立 SAMICore 原生库打进你的本地 APK。"
