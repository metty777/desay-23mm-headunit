#!/system/bin/sh
# 换网关二进制并重启（根权限）：sh /data/local/tmp/gw_swap.sh <新二进制路径>
# 不要直接在 adb 命令行里拼 pkill -f：命令行里出现 gw_watchdog.sh 会把自己杀掉，所以放进脚本文件执行。
NEW="${1:-/sdcard/gateway_new}"
pkill -f "[g]w_watchdog.sh"
pkill -x gateway
sleep 1
cd /data/local/tmp || exit 1
cp gateway gateway.bak1201
cp "$NEW" gateway && chmod 755 gateway && rm -f "$NEW"
[ -f /data/local/tmp/sota_shape.txt ] || echo object > /data/local/tmp/sota_shape.txt
echo object > /data/local/tmp/sota_shape.txt
for f in gw_up28.sh gw_watchdog.sh /data/adb/service.d/gw_watchdog.sh; do
  grep -q sota-shape-file "$f" || sed -i "s#-sota-target com.huawei.hmsforcar.onlinemanual#-sota-target com.huawei.hmsforcar.onlinemanual -sota-shape-file /data/local/tmp/sota_shape.txt#" "$f"
done
grep -c sota-shape-file gw_up28.sh gw_watchdog.sh /data/adb/service.d/gw_watchdog.sh
sh /data/local/tmp/gw_restart.sh
