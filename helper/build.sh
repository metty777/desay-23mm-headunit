#!/bin/bash
# build.sh — 构建白名单助手 APK（不依赖 Gradle；链路：aapt2 link → javac → d8 → zip → zipalign → apksigner）
# 输出：build/WhitelistHelper.apk，并同步到 android_gateway/www/WhitelistHelper.apk（网关 SOTA 载荷）
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
KS="${KS_PATH:?请先设置 KS_PATH（签名库路径）、KS_PASS（口令）、KS_ALIAS（别名）；生成方法见 README}"

echo "==> aapt2 link"
rm -rf build && mkdir -p build/classes build/dex
# 有 res/（如 res/xml/accessibility_config.xml）就先编译成资源包再 link 进去
RESARG=()
if [ -d res ] && [ -n "$(ls res 2>/dev/null)" ]; then
  echo "==> aapt2 compile res"
  "$BT/aapt2" compile --dir res -o build/res.zip
  RESARG=(-R build/res.zip)
fi
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest "${MANIFEST:-AndroidManifest.xml}" \
  ${RESARG[@]+"${RESARG[@]}"} --min-sdk-version 26 --target-sdk-version 29 --version-code 1 --version-name 1.0

echo "==> javac"
javac --release 8 -classpath "$JAR" -d build/classes $(find java stubs -name '*.java')

echo "==> d8"
"$BT/d8" --lib "$JAR" --classpath build/classes --min-api 26 --output build/dex $(find build/classes -name '*.class' | grep -v '/android/os/')

echo "==> 组装"
cp build/base.apk build/unsigned.apk
( cd build/dex && zip -q ../unsigned.apk classes.dex )
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:${KS_PASS:?}" --ks-key-alias "${KS_ALIAS:-probe}" --key-pass "pass:${KEY_PASS:-$KS_PASS}" \
  --out "build/${OUT:-WhitelistHelper.apk}" build/aligned.apk
"$BT/apksigner" verify --print-certs "build/${OUT:-WhitelistHelper.apk}" | head -3
"$BT/aapt2" dump badging "build/${OUT:-WhitelistHelper.apk}" | grep -E "^package:|launchable-activity|application-label:" | head -4

if [ "${NOSYNC:-0}" = "1" ]; then echo "==> 跳过同步网关 (NOSYNC=1)"; md5 -q "build/${OUT:-WhitelistHelper.apk}"; exit 0; fi
echo "==> 同步到网关 www"
cp "build/${OUT:-WhitelistHelper.apk}" "${GATEWAY_WWW:-../gateway/www}/WhitelistHelper.apk"
ls -l "build/${OUT:-WhitelistHelper.apk}" "${GATEWAY_WWW:-../gateway/www}/WhitelistHelper.apk"
md5 -q "build/${OUT:-WhitelistHelper.apk}"
