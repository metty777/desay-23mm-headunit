#!/system/bin/sh
# 网关手机上启动命令桥的 HTTP 服务：busybox httpd，端口 8090，根目录 /data/local/tmp/bridge，CGI 在 cgi-bin/。
# 需要 root：  sh /data/local/tmp/bridge/start.sh
# 目录约定：queue/（待执行命令）out.log（车机回传的输出）in/（车机上传的文件）pk/（给车机下载的 APK 等）
B=/data/local/tmp/bridge
mkdir -p $B/queue $B/in $B/pk
chmod 755 $B/cgi-bin/*
[ -f $B/out.log ] || : > $B/out.log
chmod 666 $B/out.log
pkill -f "busybox httpd -f -p 0.0.0.0:8090" 2>/dev/null
# Magisk 自带的 busybox；setsid 让 httpd 脱离当前 shell，adb 断开也不会被带走
(setsid /data/adb/magisk/busybox httpd -f -p 0.0.0.0:8090 -h $B >/dev/null 2>&1 &)
sleep 1
netstat -ltn | grep 8090 | head -1
