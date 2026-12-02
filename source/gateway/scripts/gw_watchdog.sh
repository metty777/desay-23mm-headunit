#!/system/bin/sh
# 网关看门狗：热点接口 ap0 有地址、且网关不在运行时，按既定参数拉起（手机重启后不连 Mac 也能恢复）。
# 安装为 Magisk 开机脚本：/data/adb/service.d/gw_watchdog.sh（开机 late_start 以 root 运行）。
# 维护时要先停它：pkill -f gw_watchdog.sh
while true; do
  if ip -4 addr show ap0 2>/dev/null | grep -q "inet "; then
    if ! pgrep -x gateway >/dev/null; then
      cd /data/local/tmp && setsid nohup sh /data/local/tmp/gw_sota.sh >/dev/null 2>&1
      echo "$(date '+%m-%d %T') watchdog: gateway started" >> /data/local/tmp/gw_watchdog.log
      sleep 5
    fi
  fi
  sleep 60
done
