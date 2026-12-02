#!/bin/bash
# build.sh — 构建 Avalon 车机助手 / 取文件小包（不依赖 Gradle；链路：aapt2 link → javac → d8 → zip → zipalign → apksigner）
#
#   ./build.sh helper   → build/AvalonHelper25.apk   包名 com.autoai.appstore（助手界面，语音"打开应用商店"拉起的就是它）
#   ./build.sh puller   → build/AvalonPuller11.apk   包名 com.avalon.puller（取文件小包：命令桥 + 自动白名单 + 无障碍自启）
#   ./build.sh all      → 两个都构建
#
# 签名：先设置环境变量 KS_PATH（签名库路径）、KS_PASS（口令）、KS_ALIAS（别名，默认 avalon）。生成方法：
#   keytool -genkeypair -keystore avalon.jks -alias avalon -keyalg RSA -keysize 2048 -validity 36500 -storepass 你的口令
# 注意：车机上已装的旧版本如果是别的签名库签的，覆盖安装会失败（INSTALL_FAILED_UPDATE_INCOMPATIBLE），要么沿用原来的签名库，要么先卸载。
# 其他可选环境变量：NOSYNC=1（不同步到 gateway/www）、GATEWAY_WWW=目录、OUT=输出文件名、MANIFEST=清单文件
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
KS="${KS_PATH:?请先设置 KS_PATH（签名库路径）、KS_PASS（口令）、KS_ALIAS（别名）；生成方法见 README}"

build_one() {
  local target="$1" manifest out
  case "$target" in
    helper) manifest="AndroidManifest_store25.xml"; out="AvalonHelper25.apk" ;;
    puller) manifest="AndroidManifest_puller11.xml"; out="AvalonPuller11.apk" ;;
    *) echo "用法: $0 helper|puller|all"; exit 1 ;;
  esac
  manifest="${MANIFEST:-$manifest}"; out="${OUT:-$out}"
  echo "==> [$target] 清单 $manifest → build/$out"

  echo "==> aapt2 compile res + link"
  rm -rf build/res.zip build/base.apk build/unsigned.apk build/aligned.apk build/classes build/dex
  mkdir -p build/classes build/dex
  "$BT/aapt2" compile --dir res -o build/res.zip
  "$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest "$manifest" \
    -R build/res.zip --min-sdk-version 26 --auto-add-overlay   # 版本号 / targetSdk 以清单文件为准

  echo "==> javac"
  javac --release 8 -Xlint:-options -classpath "$JAR" -d build/classes $(find java -name '*.java')

  echo "==> d8"
  "$BT/d8" --lib "$JAR" --min-api 26 --output build/dex $(find build/classes -name '*.class')

  echo "==> 组装"
  cp build/base.apk build/unsigned.apk
  ( cd build/dex && zip -q ../unsigned.apk classes.dex )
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
