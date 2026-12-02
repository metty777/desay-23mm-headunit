#!/bin/bash
# usb_adb.sh —— 车机 USB ADB 一次 → adb tcpip 5555 → 无线 ADB
#
#   ./usb_adb.sh on        车机侧：USB0 切从设备模式 + 把 Mac 的 adb 公钥预授权 + 起 adb gadget/adbd，并打印状态
#   ./usb_adb.sh status    只看车机 USB/adbd 状态
#   ./usb_adb.sh connect   插上数据线后在 Mac 上执行：等 USB 设备 → adb tcpip 5555 → adb connect 车机:5555
#   ./usb_adb.sh off      车机 USB0 切回 host（U 盘恢复），adbd/TCP 不动
#   ./usb_adb.sh restore  断开无线 ADB 并把车机 USB 配置恢复原状（sys.usb.config none 会停掉 adbd）
#
# 前提：守护循环在跑（tools/c2/next_session.sh hb），Mac 已连手机热点。
# 原理（均来自固件静态分析）：
#   persist.sv.debug.adb_enable=1 → init 把 USB0(a600000.ssusb, dr_mode=otg) 写成 peripheral
#   sys.usb.config=adb           → init: start adbd；adbd 挂上 functionfs 后 ffs.ready=1 → init 绑定 UDC
#   service call adb 1 i32 1 s16 "<pub>" = IAdbManager.allowDebugging(alwaysAllow, key)，uid 1000 过得了权限检查，
#                                  system_server 把公钥写进 /data/misc/adb/adb_keys（不用在车机屏幕点"允许"）
#   adb tcpip 5555               → adbd 自己设 service.adb.tcp.port（只有 adbd 域能设）
cd "$(dirname "$0")" || exit 1
CAR="${CAR:-10.173.95.65}"
PHONE="${PHONE:-10.173.95.223:5555}"
PUBFILE="$HOME/.android/adbkey.pub"
MODE=/sys/devices/platform/soc/a600000.ssusb/mode

status() {
  ./carcmd.sh "echo usb0_mode=\$(cat $MODE 2>&1); echo adb_enable=\$(getprop persist.sv.debug.adb_enable); echo adbd=\$(getprop init.svc.adbd) tcp=\$(getprop service.adb.tcp.port); echo cfg=\$(getprop sys.usb.config) state=\$(getprop sys.usb.state) ffs=\$(getprop sys.usb.ffs.ready) ctl=\$(getprop sys.usb.controller); echo UDC=\$(cat /config/usb_gadget/g1/UDC 2>&1); ls /config/usb_gadget/g1/configs/b.1/ 2>&1 | tr '\n' ' '; echo; ls /dev/usb-ffs/adb 2>&1 | tr '\n' ' '; echo; echo adb_keys=\$(wc -l < /data/misc/adb/adb_keys 2>&1)" 40
}

case "$1" in
on)
  [ -r "$PUBFILE" ] || { echo "没有 $PUBFILE"; exit 1; }
  PUB=$(tr -d '\n' < "$PUBFILE")
  echo "==> 预授权 Mac 的 adb 公钥（allowDebugging alwaysAllow=true）"
  ./carcmd.sh "service call adb 1 i32 1 s16 \"$PUB\" 2>&1 | head -3; echo adb_keys=\$(wc -l < /data/misc/adb/adb_keys 2>&1)" 30
  echo "==> USB0 切从设备模式"
  ./carcmd.sh "setprop persist.sv.debug.adb_enable 1; sleep 2; cat $MODE" 30
  echo "==> adb gadget + adbd（先 none 让 adbd 重启并重新读 adb_keys，再 adb）"
  ./carcmd.sh "setprop sys.usb.config none; sleep 2; setprop sys.usb.config adb; sleep 4; echo cfg=\$(getprop sys.usb.config) state=\$(getprop sys.usb.state)" 40
  sleep 3; status
  echo
  echo "现在把数据线插到车机 USB 口（另一端接 Mac），然后在 Mac 上执行:  ./usb_adb.sh connect"
  ;;
status) status ;;
connect)
  adb connect "$PHONE" >/dev/null 2>&1
  echo "==> 等待车机以 USB 设备身份出现（最多 120 秒）…"
  SER=""; for i in $(seq 1 60); do
    L=$(adb devices -l 2>/dev/null | grep -w "device" | grep -v "10.173.95" | head -1)
    [ -n "$L" ] && { SER=$(echo "$L" | awk '{print $1}'); break; }
    [ $((i % 10)) -eq 0 ] && echo "   还没看到设备 ($((i*2))s)。Mac 侧 USB 枚举: $(system_profiler SPUSBDataType 2>/dev/null | grep -i -E 'Product ID|Vendor ID|Manufacturer|Serial' | head -4 | tr '\n' ' ' | cut -c1-200)"
    sleep 2
  done
  [ -z "$SER" ] && { echo "车机没有以 USB 设备出现。看车机状态: ./usb_adb.sh status；看 Mac 是否检测到任何 USB 设备: system_profiler SPUSBDataType"; exit 1; }
  echo "==> USB ADB 设备: $SER"
  adb devices -l | head -5
  adb -s "$SER" shell id 2>&1 | head -1
  echo "==> adb tcpip 5555"
  adb -s "$SER" tcpip 5555 2>&1 | tail -1
  sleep 4
  adb connect "$CAR:5555" 2>&1 | tail -1
  sleep 2; adb -s "$CAR:5555" shell 'echo wireless-adb-ok; id; getprop service.adb.tcp.port' 2>&1 | head -3
  echo "==> 无线 ADB: adb connect $CAR:5555"
  ;;
off)
  ./carcmd.sh "setprop persist.sv.debug.adb_enable 3; sleep 2; echo usb0_mode=\$(cat $MODE) adbd=\$(getprop init.svc.adbd) tcp=\$(getprop service.adb.tcp.port)" 30
  echo "USB0 已切回 host（U 盘恢复）。adbd 的 TCP 监听保留（冷启动后需重做 on/connect）。"
  ;;
restore)
  ./carcmd.sh "setprop sys.usb.config none; setprop persist.sv.debug.adb_enable 3; sleep 2; echo usb0_mode=\$(cat $MODE) adbd=\$(getprop init.svc.adbd) cfg=\$(getprop sys.usb.config)" 30
  adb disconnect "$CAR:5555" >/dev/null 2>&1; echo "已恢复：USB0=host，无 adb gadget。"
  ;;
*) echo "用法: ./usb_adb.sh on|status|connect|off|restore"; sed -n '2,9p' "$0" ;;
esac
