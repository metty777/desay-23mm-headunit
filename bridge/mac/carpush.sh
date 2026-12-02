#!/bin/bash
# carpush.sh <本地文件> <车机绝对路径>   —— 把 Mac 上的文件送到车机
# 小文件（≤ 200 KB，如 APK/脚本）：base64 直接塞进命令里，经命令桥下发，不依赖车机 curl
# 大文件：先放到手机 pk/，再让车机 curl 下载
set -u
LOCAL="$1"; REMOTE="$2"; DIR="$(cd "$(dirname "$0")" && pwd)"
NAME="$(basename "$LOCAL")"; B="http://10.173.95.223:8090"
[ -f "$LOCAL" ] || { echo "no such file: $LOCAL"; exit 1; }
LMD5=$(md5 -q "$LOCAL"); SIZE=$(stat -f %z "$LOCAL")
if [ "$SIZE" -le 200000 ]; then
  B64=$(base64 < "$LOCAL" | tr -d '\n')
  RMD5=$("$DIR/carcmd.sh" "echo '$B64' | base64 -d > $REMOTE; chmod 644 $REMOTE; md5sum $REMOTE" $(( 60 + SIZE / 20000 )) | awk 'NR==1{print $1}' | tr -d '[:space:]')
else
  adb -s 10.173.95.223:5555 push "$LOCAL" "/sdcard/$NAME" >/dev/null || exit 1
  adb -s 10.173.95.223:5555 shell "su -c 'mkdir -p /data/local/tmp/bridge/pk && cp /sdcard/$NAME /data/local/tmp/bridge/pk/$NAME && rm -f /sdcard/$NAME'" >/dev/null
  RMD5=$("$DIR/carcmd.sh" "curl -s -m 600 -o $REMOTE '$B/pk/$NAME'; chmod 644 $REMOTE; md5sum $REMOTE" $(( 120 + SIZE / 200000 )) | awk 'NR==1{print $1}' | tr -d '[:space:]')
fi
if [ "$RMD5" = "$LMD5" ]; then echo "pushed: $REMOTE ($SIZE 字节) md5=$LMD5 ✔"; else echo "校验失败: 本地 $LMD5 / 车机 '$RMD5'"; exit 1; fi
