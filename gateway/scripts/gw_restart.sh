#!/system/bin/sh
# 重启手机上的网关 + 看门狗（根权限执行）：sh /data/local/tmp/gw_restart.sh
# 看门狗的 while 循环在启动时就把循环体读进内存，改了脚本文件后必须重启看门狗才生效。
# 注意 pkill -f 的模式用 [g]w_watchdog 形式，避免匹配到自己的命令行把本脚本杀掉。
pkill -f "[g]w_watchdog.sh"
pkill -x gateway
sleep 1
cd /data/local/tmp || exit 1
setsid nohup sh ./gw_watchdog.sh >/dev/null 2>&1 &
sleep 3
if ! pgrep -x gateway >/dev/null; then
  sh /data/local/tmp/gw_sota.sh >/dev/null
fi
sleep 1
echo "== processes"
ps -A | grep -E "[g]ateway|[w]atchdog"
for p in $(pgrep -x gateway); do
  echo "PID $p target: $(tr '\0' '\n' < /proc/$p/cmdline | grep -A1 sota-target | tail -1)"
done
echo "== log"
tail -n 4 /data/local/tmp/gateway.log
