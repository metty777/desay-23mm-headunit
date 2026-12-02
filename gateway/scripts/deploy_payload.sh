#!/bin/bash
# 把一个新的 APK 部署为网关 SOTA 载荷的四个文件名（功能介绍=主名，日历/虚拟形象=.2/.3）
# 用法: tools/c2/deploy_payload.sh <apk>
set -u
SRC="$1"
[ -f "$SRC" ] || { echo "apk not found: $SRC"; exit 1; }
M=$(md5 -q "$SRC")
echo "src md5=$M size=$(stat -f %z "$SRC")"
adb -s "${PHONE:-10.173.95.223:5555}" push "$SRC" /sdcard/payload_new.apk >/dev/null || exit 1
adb -s "${PHONE:-10.173.95.223:5555}" shell "su -c 'cd /data/local/tmp/www && for n in WhitelistHelper.apk WhitelistHelper.2.apk; do cp /sdcard/payload_new.apk \$n && chmod 666 \$n; done; rm /sdcard/payload_new.apk; md5sum WhitelistHelper*.apk'" | awk -v m="$M" '{print ($1==m?"OK ":"BAD") , $2}'
