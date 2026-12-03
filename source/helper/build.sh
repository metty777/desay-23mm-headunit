#!/bin/bash
# build.sh — 构建 Avalon 车机助手 / 守护服务（不依赖 Gradle；链路：aapt2 link → javac → d8 → zip → zipalign → apksigner）
#
#   ./build.sh helper   → build/AvalonHelper30.apk   包名 com.autoai.appstore（助手界面，语音"打开应用商店"拉起的就是它）
#   ./build.sh puller   → build/AvalonPuller18.apk   包名 com.avalon.puller（守护服务：命令桥 + 自动白名单 + 静默拉起守护循环）
#   ./build.sh all      → 两个都构建
#
# 签名：先设置环境变量 KS_PATH（签名库路径）、KS_PASS（口令）、KS_ALIAS（别名，默认 avalon）。生成方法：
#   keytool -genkeypair -keystore avalon.jks -alias avalon -keyalg RSA -keysize 2048 -validity 36500 -storepass 你的口令
# 注意：车机上已装的旧版本如果是别的签名库签的，覆盖安装会失败（INSTALL_FAILED_UPDATE_INCOMPATIBLE），要么沿用原来的签名库，要么先卸载。
# 其他可选环境变量：NOSYNC=1（不同步到 gateway/www）、GATEWAY_WWW=目录、OUT=输出文件名、MANIFEST=清单文件、
#   R8_JAR=r8.jar 的路径 → 用 R8 混淆/裁剪代码（类名、方法名打乱，防止反编译直接还原源码）。获取：
#     curl -LO https://dl.google.com/android/maven2/com/android/tools/r8/8.5.35/r8-8.5.35.jar
#   混淆后的类名映射写在 build/mapping.txt（只给开发者自己看，不要随安装包外传）。
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
KS="${KS_PATH:?请先设置 KS_PATH（签名库路径）、KS_PASS（口令）、KS_ALIAS（别名）；生成方法见 README}"

build_one() {
  local target="$1" manifest out
  case "$target" in
    helper) manifest="AndroidManifest_store30.xml"; out="AvalonHelper30.apk" ;;
    puller) manifest="AndroidManifest_puller18.xml"; out="AvalonPuller18.apk" ;;
    *) echo "用法: $0 helper|puller|all"; exit 1 ;;
  esac
  manifest="${MANIFEST:-$manifest}"; out="${OUT:-$out}"
  echo "==> [$target] 清单 $manifest → build/$out"

  echo "==> aapt2 compile res + link"
  rm -rf build/res.zip build/base.apk build/unsigned.apk build/aligned.apk build/classes build/dex build/classes.jar build/aapt2.pro build/mapping.txt
  mkdir -p build/classes build/dex
  "$BT/aapt2" compile --dir res -o build/res.zip
  "$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest "$manifest" \
    -R build/res.zip -A assets --min-sdk-version 26 --auto-add-overlay --proguard build/aapt2.pro   # 版本号 / targetSdk 以清单文件为准

  echo "==> javac"
  javac --release 8 -Xlint:-options -classpath "$JAR" -d build/classes $(find java -name '*.java')

  echo "==> d8（或 R8 混淆）"
  if [ -n "${R8_JAR:-}" ]; then
    ( cd build/classes && jar --create --file ../classes.jar . )
    java -cp "$R8_JAR" com.android.tools.r8.R8 --release --min-api 26 --lib "$JAR" \
      --pg-conf proguard-rules.pro --pg-conf build/aapt2.pro --pg-map-output build/mapping.txt \
      --output build/dex build/classes.jar
    echo "    已混淆：原类名 → 混淆名的对照表在 build/mapping.txt"
  else
    "$BT/d8" --lib "$JAR" --min-api 26 --output build/dex $(find build/classes -name '*.class')
  fi

  echo "==> 组装"
  cp build/base.apk build/unsigned.apk
  ( cd build/dex && zip -q ../unsigned.apk *.dex )
  "$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
  "$BT/apksigner" sign --ks "$KS" --ks-pass "pass:${KS_PASS:?}" --ks-key-alias "${KS_ALIAS:-avalon}" --key-pass "pass:${KEY_PASS:-$KS_PASS}" \
    --out "build/$out" build/aligned.apk
  "$BT/apksigner" verify --print-certs "build/$out" | head -2
  "$BT/aapt2" dump badging "build/$out" | grep -E "^package:|application-label(-zh-CN|-zh)?:|application-icon-160:" | head -4
  echo "    md5 $(md5 -q "build/$out")  size $(stat -f%z "build/$out")"

  if [ "${NOSYNC:-0}" != "1" ] && [ "$target" = "helper" ]; then
    echo "==> 同步到网关 www（SOTA 载荷）"
    mkdir -p "${GATEWAY_WWW:-../gateway/www}"
    cp "build/$out" "${GATEWAY_WWW:-../gateway/www}/WhitelistHelper.apk"
  fi
}

case "${1:-helper}" in
  all) build_one helper; build_one puller ;;
  *)  build_one "$1" ;;
esac
