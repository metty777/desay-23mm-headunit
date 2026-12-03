#!/bin/bash
# 车机"应用层"模拟器控制脚本 —— 在 Mac 上的 Android 11 AVD(car30, 1920x720) 里运行德赛车机系统应用
#
#   emu.sh start [window]        后台启动模拟器（默认无窗口；window = 带 Qt 窗口可用鼠标操作）
#   emu.sh stop                  关闭模拟器
#   emu.sh boot                  等待开机完成
#   emu.sh remount               adb root + adb remount（每次重启后 /system 可写挂载都要重做；overlay 内容保留）
#   emu.sh bootcp                推送车机启动类路径 jar + rc（做过一次即可，内容保留在 overlay 里）
#   emu.sh install <apk> [name]  用 AOSP platform 密钥重签 APK 并安装（车机系统应用都是 android.uid.system）
#   emu.sh launch eng|launcher|helper|guard   拉起工程模式 / 原厂桌面 / Avalon 车机助手 / Avalon 守护服务
#   emu.sh shot [file.png]       截图（默认 /tmp/emuapk/shot.png）
#   emu.sh adb <...>             透传 adb（已指定 emulator-5554）
#   emu.sh crash                 查看最近的车机应用崩溃
#
#   emu.sh vhal [only]           (重)启动假车辆 HAL（纯 Java HIDL 服务端，fakevhal/），再重启 CarService
#   emu.sh vhalcmd S/F/T ...      改假 HAL 的车辆状态（例: vhalcmd S CURRENT_GEAR 8；E 重发事件）
#
# 可用环境变量覆盖的默认值：
#   ANDROID_SDK_ROOT（或 ANDROID_HOME）SDK 位置       BT_VER   build-tools 版本
#   AOSP_PLATFORM_PK8 / AOSP_PLATFORM_X509   AOSP 公开的 platform 测试密钥（源码树 build/make/target/product/security/），
#                                            重签后的车机系统应用在 userdebug 模拟器里就是平台应用（uid 1000）
#   CAR_FRAMEWORK_DIR   车机 /system/framework 目录（从你自己的固件解包取，本仓库不提供）
#   AVD                 模拟器名字（默认 car30，需 1920x720 / density 160，与车机屏幕一致）
#   EMU_SERIAL          模拟器序列号（默认 emulator-5554）
set -u
S=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}}
BT=$S/build-tools/${BT_VER:-34.0.0}
DIR=$(cd "$(dirname "$0")" && pwd)
KEY=${AOSP_PLATFORM_PK8:-$DIR/aosp_platform/platform.pk8}
CERT=${AOSP_PLATFORM_X509:-$DIR/aosp_platform/platform.x509.pem}
FW=${CAR_FRAMEWORK_DIR:-$HOME/Downloads/fw157/ext/system/system/framework}
JARS=${BOOT_JARS:-"android.car.jar dsv-platformadapter.jar desaysv-phonelinklib.jar"}   # 车机 boot-*.vdex 里有、通用镜像没有的（实测这三个就够桌面/工程模式起来，可用 BOOT_JARS 追加）
A() { "$S/platform-tools/adb" -s "${EMU_SERIAL:-emulator-5554}" "$@"; }

waitboot() {
  local b="" i
  A wait-for-device
  for i in $(seq 1 40); do b=$(A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r'); [ "$b" = "1" ] && break; sleep 5; done
  echo "boot_completed=$b (~$((i*5))s)"
}

cmd=${1:-help}; shift || true
case "$cmd" in
  start)
    export ANDROID_SDK_ROOT=$S ANDROID_HOME=$S
    W=(-no-window); G=swiftshader_indirect
    if [ "${1:-}" = "window" ]; then W=(); G=host; fi          # 带窗口时用 Mac 的 GPU（Metal），比软件渲染流畅
    G=${EMU_GPU:-$G}
    exec "$S/emulator/emulator" -avd "${AVD:-car30}" -no-audio -no-boot-anim -no-snapshot -writable-system \
         -gpu "$G" -memory 4096 -cores 4 ${W[@]+"${W[@]}"} ;;   # bash 3.2 + set -u 下空数组要这样展开
  stop) A emu kill ;;
  boot) waitboot ;;
  remount)
    A root >/dev/null 2>&1; sleep 3; A wait-for-device; A remount 2>&1 | tail -1
    A shell "mount | grep -c 'overlay on /system '" | tr -d '\r' | grep -q '^1$' && echo "/system 可写(overlay)" || echo "/system 仍只读：先 disable-verity 再重启" ;;
  bootcp)
    for j in $JARS; do A push "$FW/$j" /system/framework/$j >/dev/null 2>&1; A shell "chmod 644 /system/framework/$j; chown 0:0 /system/framework/$j"; done
    BCP=$(A shell "grep BOOTCLASSPATH /init.environ.rc | head -1 | sed -E 's/^ *export BOOTCLASSPATH //'" | tr -d '\r')
    printf '# Desay head-unit boot-classpath jars (mirrors the car boot-*.vdex list)\non init\n    export BOOTCLASSPATH %s:%s\n' "$BCP" \
      "$(echo "$JARS" | tr ' ' '\n' | sed 's#^#/system/framework/#' | paste -sd: -)" > /tmp/car_boot.rc
    A push /tmp/car_boot.rc /system/etc/init/car_boot.rc >/dev/null 2>&1
    A shell "chmod 644 /system/etc/init/car_boot.rc; chown 0:0 /system/etc/init/car_boot.rc; sync"
    echo "已写入 /system/etc/init/car_boot.rc，重启后生效（zygote BOOTCLASSPATH 会多出 $(echo $JARS | wc -w | tr -d ' ') 项）" ;;
  install)
    in=$1; out=/tmp/emuapk/$(basename "${2:-$(basename "$in" .apk)}").apk; mkdir -p /tmp/emuapk
    "$BT/apksigner" sign --key "$KEY" --cert "$CERT" --out "$out" "$in" 2>/dev/null
    A install -r -g "$out" 2>&1 | grep -E "Success|Failure"      # 签名和已装版本不同会报 INSTALL_FAILED_UPDATE_INCOMPATIBLE：先卸载再装
    A shell "pm list packages -U | grep -E 'uid:1000' | grep -c desaysv" >/dev/null 2>&1 ;;
  launch)
    case "${1:-}" in
      eng) A shell am start -n com.desaysv.dsvengmode/.activity.MainActivity | tail -1 ;;
      launcher) A shell am start -n com.desaysv.launcher/.ui.activity.MainActivity | tail -1 ;;
      helper) A shell am start -n com.autoai.appstore/com.autoai.appstore.home.ui.MainActivity | tail -1 ;;
      guard) A shell am start -n com.avalon.puller/com.avalon.helper.MainActivity | tail -1 ;;
      *) echo "用法: emu.sh launch eng|launcher|helper|guard" ;;
    esac ;;
  shot) out=${1:-/tmp/emuapk/shot.png}; A exec-out screencap -p > "$out"; ls -la "$out" | awk '{print $5, $9}' ;;
  adb) A "$@" ;;
  vhal)   # (重)启动假车辆 HAL（纯 Java HIDL 服务端），并把 CarService 重启一遍
    A root >/dev/null 2>&1; sleep 2; A wait-for-device; A shell setenforce 0
    for p in $(A shell pidof app_process | tr -d '\r'); do A shell kill $p; done; sleep 1
    A shell "mkdir -p /data/local/tmp/fakevhal; [ -f /data/local/tmp/fakevhal/cmd.txt ] || : > /data/local/tmp/fakevhal/cmd.txt"
    A push "$DIR/fakevhal/build/fakevhal.jar" /data/local/tmp/fakevhal/fakevhal.jar >/dev/null 2>&1
    [ -f /data/local/tmp/fakevhal/CarService.apk ] || A push "$DIR/fakevhal/CarService.apk" /data/local/tmp/fakevhal/CarService.apk >/dev/null 2>&1
    A shell "cd /data/local/tmp/fakevhal && (CLASSPATH=/data/local/tmp/fakevhal/fakevhal.jar:/data/local/tmp/fakevhal/CarService.apk ANDROID_DATA=/data ANDROID_ROOT=/system app_process /system/bin fakevhal.FakeVhal > vhal.log 2>&1 &)"
    sleep 4; A shell "cat /data/local/tmp/fakevhal/vhal.log | head -1; lshal 2>/dev/null | grep -c vehicle" | tr '\n' ' '; echo
    if [ "${1:-}" != "only" ]; then A shell am force-stop com.android.car; sleep 1; A shell am start-service -n com.android.car/.CarService >/dev/null 2>&1; sleep 10
      A shell "pidof com.android.car >/dev/null && echo 'CarService alive' || echo 'CarService died'"; $0 crash | tail -3; fi ;;
  vhalcmd) shift; A shell "echo '$*' >> /data/local/tmp/fakevhal/cmd.txt" ;;   # 例: vhalcmd S CURRENT_GEAR 8
  crash)    A logcat -d 2>/dev/null | grep -E "FATAL EXCEPTION|AndroidRuntime: (Caused by|Process:)|Process com.desaysv.*died" | tail -10 | cut -c1-230 ;;
  *)
    sed -n '2,23p' "$0" | sed 's/^# \{0,1\}//' ;;
esac
