#!/system/bin/sh
# 网关手机上启动命令桥 HTTP 服务（busybox httpd，端口 8090，CGI 在 /data/local/tmp/bridge/cgi-bin）。
# 需要 root：sh /data/local/tmp/bridge/start.sh
B=/data/local/tmp/bridge
mkdir -p $B/cgi-bin $B/queue $B/in $B/pk
chmod 777 $B $B/queue $B/in $B/pk
[ -f $B/out.log ] || : > $B/out.log
chmod 666 $B/out.log
pkill -f "httpd.*8090" 2>/dev/null
busybox httpd -p 0.0.0.0:8090 -h $B
IP=$(ip -4 addr show wlan0 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1)
echo "bridge httpd on :8090  phone ip: ${IP:-?}"
