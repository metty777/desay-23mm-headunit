#!/bin/bash
# carpull.sh <车机绝对路径> [本地保存路径]   —— 把车机文件拉回 Mac
# 小文件（≤ 1.5 MB）：守护进程 base64 后走命令输出通道回传（不依赖车机 curl，最稳）
# 大文件：车机 curl --data-binary POST 到手机 cgi-bin/upload → in/<name> → Mac 再 GET
set -u
REMOTE="$1"; LOCAL="${2:-$(basename "$1")}"; DIR="$(cd "$(dirname "$0")" && pwd)"
NAME="$(basename "$REMOTE")"; B="http://10.173.95.223:8090"
SIZE=$("$DIR/carcmd.sh" "stat -c %s $REMOTE" 30 | head -1 | tr -d '[:space:]')
case "$SIZE" in ''|*[!0-9]*) echo "取不到 $REMOTE 的大小（文件不存在或桥没通）"; exit 1;; esac
echo "$REMOTE 大小 $SIZE 字节"
if [ "$SIZE" -le 1572864 ]; then
  WIN=$(( SIZE * 2 + 8192 ))
  CARCMD_LOGBYTES=$WIN "$DIR/carcmd.sh" "base64 $REMOTE" 120 > /tmp/.carpull_b64.txt || { echo "回传超时"; exit 1; }
  sed -n '/^[A-Za-z0-9+\/=]*$/p' /tmp/.carpull_b64.txt | tr -d '\n' | base64 -D > "$LOCAL" 2>/dev/null || \
  sed -n '/^[A-Za-z0-9+\/=]*$/p' /tmp/.carpull_b64.txt | tr -d '\n' | base64 -d > "$LOCAL"
else
  "$DIR/carcmd.sh" "curl -s -m 900 --data-binary @$REMOTE '$B/cgi-bin/upload?name=$NAME'" 900 || exit 1
  curl -s --max-time 600 -o "$LOCAL" "$B/in/$NAME" || exit 1
fi
GOT=$(stat -f %z "$LOCAL" 2>/dev/null || echo 0)
if [ "$GOT" = "$SIZE" ]; then echo "saved: $LOCAL ($GOT 字节) md5=$(md5 -q "$LOCAL") ✔"; else echo "大小不对: 期望 $SIZE 得到 $GOT（看 /tmp/.carpull_b64.txt）"; exit 1; fi
