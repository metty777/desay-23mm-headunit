#!/bin/bash
# next_session.sh <step>   —— 下次上车的一键步骤（每一步内部都调 carcmd.sh，车机不在线会直接超时退出）
#   hb       查守护循环心跳 + 脚本版本（第一步，确认桥通）
#   swap     把守护循环换成 v4（2 秒轮询、管道输出、防火墙探测+开关切换）；先确认新循环跳了再杀旧的
#   appops   给沙发管家HD 开"允许安装未知应用"
#   helper   推送并安装助手 v25（AvalonHelper25.apk，图标宫格界面）
#   puller   装守护服务 v11（自动白名单 + 无障碍自启 + 守护脚本 v4）+ 重拉界面 + 开无障碍/SAW
#   stop     杀掉当前守护循环（测无障碍能否在 2~3 分钟内自己把守护拉起来）
#   usb      切 USB 从设备模式（给 Mac 用数据线做 adb 授权）
#   adb      Mac 侧等车机出现在 adb devices → 授权后 adb tcpip 5555 → adb connect
#   tap X Y  远程点车机屏幕
#   shot     车机截图拉回 Mac（看按钮位置用）
set -u
DIR="$(cd "$(dirname "$0")" && pwd)"; cd "$DIR"
STEP="${1:-}"; CAR="10.173.95.65"; PHONE="10.173.95.223:5555"; PB="http://10.173.95.223:8090"
cmd() { ./carcmd.sh "$1" "${2:-90}"; }
# 车上旧版守护服务(≤v8)的桥有"输出滞后一条"的 bug：装好 Puller9 之前用滞后模式，装好后 /tmp/.puller9 存在 → 正常模式
export LAG_WAIT=6
if [ -f /tmp/.puller9 ]; then export CARCMD_LAG=0; else export CARCMD_LAG=1; fi
need_car() { [ "${CARCMD_DRY:-0}" = "1" ] && return 0; ping -c1 -W1 $CAR >/dev/null 2>&1 || echo "注意：车机 $CAR 没回 ping（可能屏蔽了 ICMP），继续尝试…"; }
wait_bridge() { for i in $(seq 1 30); do if ./carcmd.sh "echo alive" 6 >/dev/null 2>&1; then echo "桥已恢复 (${i}×6s)"; return 0; fi; done; echo "桥 3 分钟没恢复"; return 1; }

case "$STEP" in
hb)
  need_car
  cmd 'echo "hb_age=$(( $(date +%s) - $(cat /sdcard/c2d/hb 2>/dev/null) ))s busy=$(cat /sdcard/c2d/busy 2>/dev/null)"; head -c 80 /sdcard/c2/daemon.sh | tail -c 50; echo; cmd package list packages --show-versioncode | grep -E "autoai|avalon|shafa|jiakechong"' 60
  ;;
swap)
  need_car
  cmd 'mkdir -p /data_fota/c2' 20
  ./carpush.sh "$DIR/../daemon.sh" /data_fota/c2/daemon.sh 120 || { echo "守护脚本推送失败，不动旧循环"; exit 1; }   # daemon.sh 由 helper/extract_daemon.py 生成
  # 这条命令会杀掉正在执行它的旧循环，所以：CARCMD_RAW 不加管道包装；输出自己写到 out.swap；退出后由后台小进程复制成 out 并打 done 标记
  CARCMD_RAW=1 ./carcmd.sh 'exec > /sdcard/c2d/out.swap 2>&1; for p in /proc/[0-9]*; do grep -q "c2/daemon.sh" $p/cmdline 2>/dev/null && kill -9 ${p#/proc/} 2>/dev/null; done; rm -f /sdcard/c2/cmd2 /sdcard/c2d/hb /sdcard/c2d/done /sdcard/c2d/out /sdcard/c2d/pid; NOW0=$(date +%s); sh /data_fota/c2/daemon.sh; sleep 4; NP=$(cat /sdcard/c2d/pid 2>/dev/null); HB=$(cat /sdcard/c2d/hb 2>/dev/null); echo "NOW0=$NOW0 HB=$HB pid=$NP"; for p in /proc/[0-9]*; do q=${p#/proc/}; [ "$q" = "$NP" ] && continue; grep -q "daemon.sh" $p/cmdline 2>/dev/null && kill -9 $q 2>/dev/null; done; echo "loops left: $(for p in /proc/[0-9]*; do grep -q daemon.sh $p/cmdline 2>/dev/null && echo ${p#/proc/}; done | tr "\n" " ")"; ( sleep 2; cat /sdcard/c2d/out.swap > /sdcard/c2d/out; chmod 666 /sdcard/c2d/out; touch /sdcard/c2d/done; chmod 666 /sdcard/c2d/done ) &' 120
  echo "验证新循环（应在 3 秒内返回）:"; T0=$(date +%s); ./carcmd.sh 'echo v4-ok; getprop debug.avalon.ver' 30; echo "(耗时 $(( $(date +%s) - T0 ))s)"
  ;;
appops)
  need_car
  cmd 'cmd appops set com.shafa.markethd REQUEST_INSTALL_PACKAGES allow; cmd appops get com.shafa.markethd | grep REQUEST_INSTALL' 30
  ;;
helper)
  need_car
  cmd 'mkdir -p /data_fota/c2' 20
  APK="$DIR/../../helper/build/AvalonHelper25.apk"; [ -f "$APK" ] || { echo "先构建：cd helper && KS_PATH=... KS_PASS=... ./build.sh helper"; exit 1; }
  ./carpush.sh "$APK" /data_fota/c2/AvalonHelper25.apk || exit 1
  # 会话流式安装（uid 1000 直接 cmd package install <data_fota 下的文件> 会被 SELinux 拒绝）
  cmd 'SID=$(cmd package install-create -r | tr -dc 0-9); cat /data_fota/c2/AvalonHelper25.apk | cmd package install-write -S $(stat -c %s /data_fota/c2/AvalonHelper25.apk) $SID base.apk -; cmd package install-commit $SID; cmd package list packages --show-versioncode | grep -E "autoai"' 180
  ;;
puller)
  need_car
  APK="$DIR/../../helper/build/AvalonPuller11.apk"; [ -f "$APK" ] || { echo "先构建：cd helper && KS_PATH=... KS_PASS=... ./build.sh puller"; exit 1; }
  ./carpush.sh "$APK" /data_fota/c2/AvalonPuller11.apk || exit 1
  cmd 'SID=$(cmd package install-create -r | tr -dc 0-9); cat /data_fota/c2/AvalonPuller11.apk | cmd package install-write -S $(stat -c %s /data_fota/c2/AvalonPuller11.apk) $SID base.apk -; cmd package install-commit $SID; cmd activity start -n com.avalon.puller/com.avalon.helper.MainActivity; echo installed-puller11' 12 || true
  echo "装守护服务会断桥（桥就跑在守护服务进程里），等它自己回来…"; wait_bridge || { echo "请在助手「工具」页点「守护服务」"; exit 1; }
  touch /tmp/.puller9; export CARCMD_LAG=0   # Puller9 起桥已修，之后用正常模式
  cmd 'cmd appops set com.avalon.puller SYSTEM_ALERT_WINDOW allow; NEW=com.avalon.puller/com.avalon.helper.AutoService; CUR=$(cmd settings get secure enabled_accessibility_services | tr -d "\r"); case "$CUR" in *AutoService*) echo "already enabled: $CUR";; ""|null) cmd settings put secure enabled_accessibility_services $NEW;; *) cmd settings put secure enabled_accessibility_services "$CUR:$NEW";; esac; cmd settings put secure accessibility_enabled 1; echo "a11y=$(cmd settings get secure enabled_accessibility_services)"; cmd package list packages --show-versioncode | grep -E "avalon"' 60
  echo "等 10 秒看无障碍服务有没有连上（trigger.log 会写 AUTO 无障碍服务已连接）…"; sleep 10
  cmd 'grep -a AUTO /data/data/com.avalon.puller/files/trigger.log | tail -3' 30
  ;;
stop)
  need_car
  # done 标记要等命令进程退出、输出落盘后再打，否则桥会读到半截输出：用后台 sleep 2 延后打标记
  # done 标记要等命令退出、输出落盘后再打，所以由后台小进程延迟收尾（见 swap 的说明）
  CARCMD_RAW=1 ./carcmd.sh 'exec > /sdcard/c2d/out.swap 2>&1; rm -f /sdcard/c2/cmd2; echo "stopping loop $PPID"; kill -9 $PPID; ( sleep 2; cat /sdcard/c2d/out.swap > /sdcard/c2d/out; chmod 666 /sdcard/c2d/out; touch /sdcard/c2d/done; chmod 666 /sdcard/c2d/done ) &' 40 || true
  echo "守护循环已停，$(( 120 )) 秒后无障碍服务才会认为它死了；等它自动进控制台拉起（最多 5 分钟）…"
  wait_bridge && ./next_session.sh hb
  ;;
usb)
  need_car
  cmd 'setprop persist.sv.debug.adb_enable 1; echo "adb_enable=$(getprop persist.sv.debug.adb_enable) usb_state=$(getprop sys.usb.state)"; ls /data/misc/adb/ 2>&1 | head -5' 30
  echo ">>> 请用数据线把 Mac 接到车机 USB 口（a600000 那个口，通常是前面板数据口）。然后运行 ./next_session.sh adb"
  ;;
adb)
  # 注意：手机既走 USB(c6g6us9ht8jzv8nn) 又走 TCP(10.173.95.223:5555)，这两条都要从列表里排除，剩下的才是车机
  adb kill-server; adb start-server >/dev/null 2>&1
  echo "等待车机出现在 adb devices（90 秒）…"
  FOUND=""
  for i in $(seq 1 45); do
    L=$(adb devices | grep -v -E 'List|^$|10\.173\.95|c6g6us9ht8jzv8nn' | head -1)
    if [ -n "$L" ]; then FOUND="$L"; echo "发现: $L"; break; fi
    sleep 2
  done
  [ -z "$FOUND" ] && { echo "没发现车机 USB 设备：换一个 USB 口 / 换数据线；车机工程模式里 ADB 开关是 1 吗？"; exit 1; }
  SERIAL=$(echo "$FOUND" | awk '{print $1}')
  for i in $(seq 1 60); do
    S=$(adb devices | awk -v s="$SERIAL" '$1==s{print $2}')
    [ "$S" = "device" ] && break
    echo "状态=$S（等你在车机屏幕上点「允许 USB 调试」）"; sleep 2
  done
  [ "$S" != "device" ] && { echo "车机一直没授权"; exit 1; }
  echo "已授权，转 TCP 5555…"; adb -s "$SERIAL" tcpip 5555; sleep 4
  adb connect $CAR:5555; adb connect 10.173.95.223:5555 >/dev/null; adb devices
  echo "无线 ADB：adb connect $CAR:5555"
  ;;
tap) need_car; cmd "cmd input tap ${2:-0} ${3:-0}; echo tapped" 20 ;;
shot)
  need_car
  cmd 'screencap -p /sdcard/c2d/s.png; ls -la /sdcard/c2d/s.png' 30
  ./carpull.sh /sdcard/c2d/s.png /tmp/car_shot.png && echo "截图: /tmp/car_shot.png"
  ;;
*) sed -n '2,17p' "$0"; exit 1 ;;
esac
