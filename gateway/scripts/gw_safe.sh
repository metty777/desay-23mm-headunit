#!/system/bin/sh
# 安全模式：只抓包（MITM+DNS），不做任何注入/替换
pkill -f '/data/local/tmp/gateway' 2>/dev/null
pkill -x gateway 2>/dev/null
sleep 1
cd /data/local/tmp || exit 1
setsid nohup ./gateway -setup \
  -www /data/local/tmp/www \
  -dump '*' \
  -catch 9000,1883,8883,8084 \
  -log /data/local/tmp/gateway.log \
  >/dev/null 2>&1 &
sleep 1
echo "restarted(safe), pid=$(pgrep -x gateway)"
