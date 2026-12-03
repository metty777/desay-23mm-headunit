#!/bin/bash
# 假车辆 HAL（纯 Java HIDL 服务端）构建：javac → d8 → build/fakevhal.jar。
# 桩类只参与编译，不进 dex（运行时用框架 + CarService.apk 里的真类）。任何一步失败都直接报错退出。
set -e
DIR=$(cd "$(dirname "$0")" && pwd); SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}}; BT=$SDK/build-tools/${BT_VER:-34.0.0}
JAVAC=${JAVAC:-javac}; PLAT=${ANDROID_PLATFORM:-$SDK/platforms/android-34/android.jar}     # 运行时还需要车机的 CarService.apk 放在本目录（提供 HIDL 生成类）
rm -rf "$DIR/build" && mkdir -p "$DIR/build/classes" "$DIR/build/dex"
if ! $JAVAC --release 8 -Xlint:-options -Xlint:unchecked -classpath "$PLAT:$DIR/stubs" -d "$DIR/build/classes" $(find "$DIR/src" "$DIR/stubs" -name '*.java') > "$DIR/build/javac.log" 2>&1; then
  echo "javac FAILED:"; grep -v -E "^Note:|warning" "$DIR/build/javac.log"; exit 1; fi
if ! "$BT/d8" --min-api 26 --lib "$PLAT" --output "$DIR/build/dex" $(find "$DIR/build/classes/fakevhal" -name '*.class') > "$DIR/build/d8.log" 2>&1; then
  echo "d8 FAILED:"; grep -v -E "WARNING|restricted|native-access" "$DIR/build/d8.log"; exit 1; fi
(cd "$DIR/build/dex" && zip -q -r "$DIR/build/fakevhal.jar" classes.dex)
ls -la "$DIR/build/fakevhal.jar" | awk '{print "built:", $5, "bytes", $9}'
