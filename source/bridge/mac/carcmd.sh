#!/bin/bash
# carcmd.sh "<command to run on the car as uid 1000>" [timeout_s]
# Mac → 手机命令队列(10.173.95.223:8090/cgi-bin/push) → 车机取文件小包(BridgeService) → /sdcard/c2/cmd2
#   → 守护循环(uid 1000) 执行 → /sdcard/c2d/out → 回传到手机 out.log → Mac 读取(cgi-bin/log)
#
# 注意：守护循环把命令的 stdout/stderr 重定向到 /sdcard/c2d/out（FUSE 文件）。
# 这台车的 SELinux 不允许 system_server 经 binder 接收 FUSE 文件描述符，而 `cmd` 工具会把
# in/out/err 三个 fd 交给 system_server → 直接跑 `cmd ...` 会报 "Failed transaction (2147483646)"。
# 所以这里统一把命令包进 `{ ...; } 2>&1 | cat`，让 cmd 看到的是管道而不是 FUSE 文件。
CMD="$1"; TO="${2:-60}"; TOK="__END_$(date +%s)_$RANDOM__"
# Mac 不在手机热点 Wi-Fi 时用 CARCMD_BASE=http://127.0.0.1:18090/cgi-bin（先 adb forward tcp:18090 tcp:8090）
B="${CARCMD_BASE:-http://10.173.95.223:8090/cgi-bin}"
# CARCMD_RAW=1：不加管道包装（给"要杀掉守护循环自己"的命令用，见 next_session.sh swap/stop）
if [ "${CARCMD_RAW:-0}" = "1" ]; then BODY="$CMD
echo $TOK"; else BODY="{ $CMD; echo \"[rc=\$?]\"; } 2>&1 | cat; echo $TOK"; fi
# 车上的旧版取文件小包（≤v8）有个 bug：残留的 done 标记会让每条命令读到上一条的输出（输出滞后一条）。
# CARCMD_LAG=1 的绕法：先发本条命令，等它被执行完，再发一条"冲刷"命令把它的输出顶出来，然后从日志里取本条的块。
if [ "${CARCMD_LAG:-0}" = "1" ]; then
  curl -s --max-time 5 "$B/clear" >/dev/null
  curl -s --max-time 5 -X POST --data-binary "$BODY" "$B/push" >/dev/null
  sleep "${LAG_WAIT:-7}"
  curl -s --max-time 5 -X POST --data-binary "echo flush" "$B/push" >/dev/null
  sleep 4
  OUT=$(curl -s --max-time 8 "$B/log?${CARCMD_LOGBYTES:-262144}")
  if [ -n "$OUT" ] && echo "$OUT" | grep -q "$TOK"; then
    echo "$OUT" | awk -v tok="$TOK" '
      /=====BEGIN/ { blk=""; inb=1; next }
      /=====END/   { if (inb && index(blk, tok) > 0) { printf "%s", blk; found=1 } inb=0; next }
      inb { blk = blk $0 "\n" }
      END { exit found ? 0 : 1 }' | grep -v "$TOK"
    exit 0
  fi
  echo "(lag mode timeout after $(( LAG_WAIT + 4 ))s; queue=$(curl -s --max-time 3 "$B/queue"))"; exit 1
fi
if [ "${CARCMD_DRY:-0}" = "1" ]; then printf "%s\n" "$BODY"; exit 0; fi
curl -s --max-time 5 "$B/clear" >/dev/null
curl -s --max-time 5 -X POST --data-binary "$BODY" "$B/push" >/dev/null
for ((i=0;i<TO;i++)); do
  sleep 1
  OUT=$(curl -s --max-time 8 "$B/log?${CARCMD_LOGBYTES:-65536}")
  if [ -n "$OUT" ] && echo "$OUT" | grep -q "$TOK"; then
    echo "$OUT" | sed -n '/=====BEGIN/,$p' | grep -v "=====BEGIN\|=====END\|$TOK"; exit 0
  fi
done
echo "(timeout after ${TO}s; queue=$(curl -s --max-time 3 "$B/queue"); car reachable: $(ping -c1 -W1 10.173.95.65 >/dev/null 2>&1 && echo yes || echo NO))"; exit 1
