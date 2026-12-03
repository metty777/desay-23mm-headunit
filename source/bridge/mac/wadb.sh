#!/bin/bash
# wadb.sh —— 车机无线 ADB（走 Android 11 自带的「无线调试」TLS 通道；不插线、不弹窗）
#
#   ./wadb.sh status            看车机 USB/adbd/TLS 状态、热点 BSSID、监听端口
#   ./wadb.sh on                起 adbd + 信任当前热点 + 开无线调试，打印 TLS 端口 P
#   ./wadb.sh pair [CODE]       用自定密码开配对服务（事务 9），打印配对端口 Q 和 adb pair 命令
#   ./wadb.sh connect           Mac 在热点 Wi-Fi 上：adb connect 车机:P
#   ./wadb.sh relay P [Q ...]    Mac 不在热点上：经网关手机 USB 中继（tcpfwd + adb forward），之后
#                               adb pair 127.0.0.1:Q CODE / adb connect 127.0.0.1:P
#   ./wadb.sh keep              连上后：钥匙永不过期 + 开 TCP 5555（更稳）
#   ./wadb.sh usbkey            备用路线：数据线 + 从设备模式，车机弹不出确认框时用事务 1 直接批准
#   ./wadb.sh off               关无线调试并把 sys.usb.config 改回原值
#
# 前提：车机醒着、连着手机热点、uid 1000 守护循环在跑（carcmd.sh 能通）。
#
# 原理（全部对着车机自己的代码核过：services.jar / framework.jar / adbd / libadbd_auth / sepolicy）：
#   1) adbd 是 init 里的 disabled 服务，只有 sys.usb.config 含 adb 时才被 start。
#      system_server 的 ctl.start=adbd 被 SELinux 挡死（ctl_adbd_prop 只给了 usbd），
#      所以框架自己起不了 adbd —— 由我们 uid 1000 的守护进程 setprop sys.usb.config adb 来起。
#   2) adbd 的 Wi-Fi 线程轮询 persist.adb.tls_server.enable，=1 就起 TLS 服务并写 service.adb.tls.port。
#      该属性标签 system_adbd_prop，只有 system_server 能设 → 用 IAdbManager 事务 4
#      allowWirelessDebugging(true, bssid)：先把当前热点 BSSID 写进可信网络表，再由 system_server
#      写 adb_wifi_enabled=1 / persist.adb.tls_server.enable=1。不需要配对码，不碰任何界面。
#   3) TLS 握手（adbd_tls_verify_cert）只认 /adb_keys + /data/misc/adb/adb_keys 里的公钥，
#      不认就直接断，没有「待确认」提示。allowDebugging（事务 1）必须有 pending 请求才生效，
#      所以钥匙只能靠「配对成功」写进去。
#   4) 配对码（事务 8）是随机数且只用带权限的广播发出来，拿不到；QR 配对（事务 9）
#      enablePairingByQrCode(serviceName, password) 的 password 就是配对码，由调用方指定 → 自己定。
#      车机上没有相机也不影响：事务 9 不查 isAdbWifiQrSupported。
#   5) 配对端口只在受保护广播里发，这里从 /proc/net/tcp{,6} 的 LISTEN 表里 diff 出来
#      （system_app 可读 proc_net）。
cd "$(dirname "$0")" || exit 1
CAR="${CAR:-10.173.95.65}"
PHONE="${PHONE:-c6g6us9ht8jzv8nn}"
USB_DEFAULT="${USB_DEFAULT:-none}"
ORIGF=/tmp/.wadb_usb_cfg
PUBDIR=/data/local/tmp

cc() { ./carcmd.sh "$1" "${2:-30}"; }
prop() { cc "getprop $1" 20 | tr -d '\r\n'; }
bssid() {
  [ -n "$BSSID" ] && { echo "$BSSID"; return; }
  cc "dumpsys wifi | grep -i -o -m1 'BSSID: [0-9a-fA-F:]*' | cut -d' ' -f2" 40 | tr -d '\r\n'
}
# 车机 LISTEN 端口（十六进制，空格分隔）
listen_hex() { cc "cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null | grep ' 0A ' | cut -d: -f3 | cut -d' ' -f1 | sort -u | tr '\\n' ' '" 30 | tr -d '\r'; }
hex2dec() { for h in $1; do echo $((16#$h)); done | sort -n | tr '\n' ' '; echo; }
waitprop() { # name expected tries
  local v i; for ((i=0;i<$3;i++)); do v=$(prop "$1"); [ "$v" = "$2" ] && { echo "$v"; return 0; }; sleep 2; done; echo "$v"; return 1
}
ensure_fwd() {
  [ -x tcpfwd_arm64 ] && return 0
  local go; go=$(command -v go 2>/dev/null || ls "$HOME/.workbuddy/toolchain/go/bin/go" 2>/dev/null | head -1)
  [ -n "$go" ] || { echo "缺少 tcpfwd_arm64，也没有 Go 工具链可编（见 tcpfwd/main.go）"; exit 1; }
  (cd tcpfwd && GOOS=android GOARCH=arm64 CGO_ENABLED=0 "$go" build -trimpath -o ../tcpfwd_arm64 .) || exit 1
}
# 在网关手机上起 tcpfwd，并把 Mac 的同号端口 adb forward 过去（Mac 127.0.0.1:R → 手机 → 车机:R）
relay_setup() {
  [ $# -ge 1 ] || { echo "relay_setup 需要至少一个端口"; return 1; }
  adb -s "$PHONE" get-state >/dev/null 2>&1 || { echo "网关手机没连 USB（$PHONE）"; return 1; }
  ensure_fwd
  local args="" R
  for R in "$@"; do args="$args $R:$CAR:$R"; done
  adb -s "$PHONE" push tcpfwd_arm64 $PUBDIR/tcpfwd >/dev/null || return 1
  adb -s "$PHONE" shell "chmod 755 $PUBDIR/tcpfwd; pkill -f 'tc[p]fwd'; setsid $PUBDIR/tcpfwd $args >$PUBDIR/tcpfwd.log 2>&1 &"
  for R in "$@"; do adb -s "$PHONE" forward "tcp:$R" "tcp:$R" >/dev/null; done
  sleep 1; adb -s "$PHONE" shell "cat $PUBDIR/tcpfwd.log"
  echo "中继已建：Mac 127.0.0.1:{$(echo "$@" | tr ' ' ',')} → 手机 → $CAR 同号端口"
}

case "$1" in
status)
  echo "--- 车机 ---"
  cc 'echo usb_cfg=$(getprop sys.usb.config) usb_state=$(getprop sys.usb.state) adb_enable=$(getprop persist.sv.debug.adb_enable); echo adbd=$(getprop init.svc.adbd) tls_enable=$(getprop persist.adb.tls_server.enable) tls_port=$(getprop service.adb.tls.port) guid=$(getprop persist.adb.wifi.guid) tcp_port=$(getprop service.adb.tcp.port); echo wifi_port=$(service call adb 10 2>&1 | head -2 | tr "\n" " ")'
  echo "启动链状态: $(cc 'echo vbs=$(getprop ro.boot.verifiedbootstate) locked=$(getprop ro.boot.flash.locked) unlockable=$(getprop ro.oem_unlock_supported) veritymode=$(getprop ro.boot.veritymode) device_state=$(getprop ro.boot.vbmeta.device_state) slot=$(getprop ro.boot.slot_suffix) type=$(getprop ro.build.type) debuggable=$(getprop ro.debuggable) avb=$(getprop ro.boot.avb_version)' 30 | tr -d '\r')"
  echo "bssid: $(bssid)"
  echo "listen(dec): $(hex2dec "$(listen_hex)")"
  echo "--- Mac ---"
  adb devices -l | grep -v -e List -e '^$'
  ;;
on)
  echo "==> 起 adbd"
  prev=$(prop sys.usb.config); echo "    原 sys.usb.config=$prev"; echo "${WADB_PREV_CFG:-$prev}" > "$ORIGF"
  cc 'setprop sys.usb.config adb' 20
  s=$(waitprop init.svc.adbd running 8); echo "    init.svc.adbd=$s"
  [ "$s" = running ] || { echo "adbd 没起来。看 ./usb_adb.sh status / init 日志"; exit 1; }
  echo "==> 信任当前热点 + 开无线调试"
  B=$(bssid); echo "    bssid=$B"
  [ -n "$B" ] && [ "$B" != "<none>" ] || { echo "拿不到热点 BSSID（车机没连 Wi-Fi？或用 BSSID=xx:xx:.. ./wadb.sh on 指定）"; exit 1; }
  cc "service call adb 4 i32 1 s16 \"$B\"" 30
  P=""
  for ((i=0;i<8;i++)); do p=$(prop service.adb.tls.port); [ -n "$p" ] && [ "$p" != "-1" ] && { P=$p; break; }; sleep 2; done
  echo "    tls_enable=$(prop persist.adb.tls_server.enable) tls_port=$P guid=$(prop persist.adb.wifi.guid)"
  echo "    listen(dec): $(hex2dec "$(listen_hex)")"
  [ -n "$P" ] || { echo "TLS 端口没出来（框架 10 秒内没等到会自动关掉 adb_wifi_enabled，重点一遍 on 即可）"; exit 1; }
  echo
  echo "无线调试已开：P=$P"
  echo "  下一步：./wadb.sh pair            → 拿到配对端口 Q"
  echo "          Mac 在热点上：  adb pair $CAR:Q <CODE> && adb connect $CAR:$P"
  echo "          Mac 不在热点：  ./wadb.sh relay $P Q  再 adb pair 127.0.0.1:Q <CODE> && adb connect 127.0.0.1:$P"
  ;;
pair)
  CODE="${2:-246810}"; NAME="${3:-metty}"
  P=$(prop service.adb.tls.port); [ -n "$P" ] || { echo "无线调试没开，先 ./wadb.sh on"; exit 1; }
  before=$(hex2dec "$(listen_hex)")
  cc "service call adb 9 s16 \"$NAME\" s16 \"$CODE\"" 30
  Q=""
  for ((i=0;i<8;i++)); do sleep 2
    after=$(hex2dec "$(listen_hex)")
    for p in $after; do case " $before " in *" $p "*) ;; *) [ "$p" != "$P" ] && Q="$Q $p";; esac; done
    [ -n "$Q" ] && break
  done
  echo "TLS 端口 P=$P   配对端口 Q=${Q:-未找到}"
  echo "配对服务日志：$(cc 'logcat -d -t 400 -s AdbDebuggingManager:* NsdService:* adbd:* | grep -i -E "pairing|Unable|register|Setup mdns|Failed" | tail -6 | cut -c1-160' 40)"
  [ -n "$Q" ] || { echo "没 diff 出配对端口。手动看：./carcmd.sh \"cat /proc/net/tcp6 | grep ' 0A '\""; exit 1; }
  echo
  echo "Mac 在热点上：  adb pair $CAR:$(echo $Q | awk '{print $NF}') $CODE && adb connect $CAR:$P"
  echo "Mac 不在热点：  ./wadb.sh relay $P $(echo $Q | awk '{print $NF}')  然后 adb pair 127.0.0.1:$(echo $Q | awk '{print $NF}') $CODE && adb connect 127.0.0.1:$P"
  ;;
relay)
  shift
  relay_setup "$@" || exit 1
  echo "  adb pair 127.0.0.1:<Q> <CODE>  /  adb connect 127.0.0.1:<P>"
  ;;
connect)
  shift; T="${1:-$CAR:$(prop service.adb.tls.port)}"
  adb connect "$T" 2>&1 | tail -1
  sleep 1; adb -s "$T" shell 'id; getprop ro.build.fingerprint; getprop service.adb.tls.port' 2>&1 | head -3
  ;;
keep)
  T="${2:-$CAR:$(prop service.adb.tls.port)}"
  adb -s "$T" shell 'settings put global adb_allowed_connection_time 0; settings get global adb_allowed_connection_time; wc -l /data/misc/adb/adb_keys'
  echo "==> 顺手开传统 TCP 5555（adbd 自行重启；不受无线调试开关/Wi-Fi 抖动影响）"
  adb -s "$T" tcpip 5555 2>&1 | tail -1
  sleep 6
  # adbd 重启后 TLS 端口会变；连接方式按来路决定：走中继就中继 5555，直连就连 车机:5555
  case "$T" in 127.0.0.1:*) relay_setup 5555 >/dev/null || exit 1; C=127.0.0.1:5555;; *) C=$CAR:5555;; esac
  adb connect "$C" 2>&1 | tail -1
  adb -s "$C" shell 'id; getprop service.adb.tcp.port; getprop init.svc.adbd; getprop service.adb.tls.port' 2>&1 | head -4
  echo "以后直接 adb connect $C。钥匙已设为永不过期。连接期间不要动 sys.usb.config（改成别的会 stop adbd），关的时候用 ./wadb.sh off。"
  ;;
usbkey)
  # 备用路线（配对服务起不来时用）：数据线 + USB0 从设备模式。车机没有设置里的确认界面，弹窗永远出不来，
  # 但 adbd 的授权请求会一直挂着；这时用事务 1 allowDebugging(true, 公钥) 直接批准，钥匙就进 adb_keys 了。
  [ -r "$HOME/.android/adbkey.pub" ] || { echo "没有 ~/.android/adbkey.pub"; exit 1; }
  PUB=$(tr -d '\n' < "$HOME/.android/adbkey.pub")
  cc 'setprop sys.usb.config adb' 20; s=$(waitprop init.svc.adbd running 8); echo "adbd=$s"
  cc 'setprop persist.sv.debug.adb_enable 1' 20
  echo "把数据线插到车机 USB 口（等 Mac 枚举，最多 120 秒）…"
  L=""
  for ((i=0;i<60;i++)); do
    L=$(adb devices -l 2>/dev/null | grep -w -E 'device|unauthorized' | grep -v -e "$CAR" -e 127.0.0.1 -e "$PHONE" | head -1)
    [ -n "$L" ] && break; sleep 2
  done
  [ -n "$L" ] || { echo "车机没以 USB 设备出现（USB0 切从设备模式: $(cc 'cat /sys/devices/platform/soc/a600000.ssusb/mode' 20)）"; exit 1; }
  SER=$(echo "$L" | awk '{print $1}'); echo "USB 设备: $L"
  echo "==> 车机此刻挂着一个待确认的授权请求，用事务 1 直接批准"
  cc "service call adb 1 i32 1 s16 \"$PUB\"" 30
  sleep 3; adb devices -l | grep -w "$SER"; adb -s "$SER" shell id 2>&1 | head -1
  echo "钥匙已进 adb_keys。接着 ./wadb.sh on → ./wadb.sh connect（不需要配对）；最后 ./wadb.sh keep 开 TCP 5555。"
  ;;
off)
  cc 'service call adb 5' 20
  prev=$(cat "$ORIGF" 2>/dev/null || echo "$USB_DEFAULT")
  cc "setprop sys.usb.config $prev" 20 >/dev/null
  adb disconnect >/dev/null 2>&1
  echo "已关：persist.adb.tls_server.enable=$(prop persist.adb.tls_server.enable) adbd=$(prop init.svc.adbd) usb_cfg=$(prop sys.usb.config)"
  ;;
*) sed -n '2,12p' "$0" ;;
esac
