#!/system/bin/sh
# 守护入口 v5.1：工程模式(uid1000 全功能) 或 守护服务开机静默拉起(uid10046 保活心跳)。双文件：本入口 + daemon_body.sh
#  优先级：uid1000 权威 → 杀掉旧循环接管全功能；uid10046 只在 daemon_hb 冷(>45s)时补一个保活循环（kill 不动 uid1000 循环）
#  无障碍链已删（纯静默，不再自动开工程模式页面）
D=/sdcard/c2d
mkdir -p $D
chmod 777 $D
ME=$(id -u)
P=$(cat $D/pid 2>/dev/null)
if [ "$ME" = 1000 ]; then
  if [ -n "$P" ] && [ -e /proc/$P ]; then kill -9 $P 2>/dev/null && echo "killed old loop pid $P"; fi
  rm -f $D/pid
else
  if [ -n "$P" ] && [ -e /proc/$P ]; then
    CL=$(tr '\0' ' ' < /proc/$P/cmdline 2>/dev/null)
    case "$CL" in *daemon_body*) echo "daemon body already running pid $P"; exit 0 ;; esac
  fi
  NOW=$(date +%s); HB=$(cat $D/daemon_hb 2>/dev/null)
  if [ -n "$HB" ] && [ $((NOW - HB)) -lt 45 ]; then echo "daemon heartbeat fresh ($((NOW - HB))s ago)"; exit 0; fi
  rm -f $D/pid
fi
setsid sh /sdcard/c2/daemon_body.sh < /dev/null > /dev/null 2>&1 &
sleep 1
NP=$(cat $D/pid 2>/dev/null)
echo "daemon started (uid=$ME, body pid $NP)"
