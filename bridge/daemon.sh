#!/system/bin/sh
# 车机 uid 1000 守护循环 v3：只读 /sdcard/c2/cmd2（内容变化才执行）；输出写到自己建的 /sdcard/c2d
#  v3：① 心跳 2 秒一跳 ② 命令输出经管道再落盘（cmd 工具不能把 FUSE 文件交给 system_server）
#       ③ 防重复：有 pid 文件时看进程还在不在；没有 pid 文件(旧 v2 循环)时看心跳 45 秒内有没有跳 ④ 防火墙每 30 秒清一次
D=/sdcard/c2d
C=/sdcard/c2/cmd2
mkdir -p $D
chmod 777 $D
P=$(cat $D/pid 2>/dev/null)
if [ -n "$P" ]; then
  if [ -e /proc/$P ] && grep -q daemon /proc/$P/cmdline 2>/dev/null; then echo "daemon already running pid $P"; exit 0; fi
else
  NOW=$(date +%s); HB=$(cat $D/hb 2>/dev/null)
  if [ -n "$HB" ] && [ $((NOW - HB)) -lt 45 ]; then echo "daemon already alive (hb $((NOW - HB))s ago)"; exit 0; fi
fi
(
echo $(sh -c 'echo $PPID') > $D/pid
LAST=''; N=0
while true; do
  if [ -f $C ]; then
    CUR=$(cat $C 2>/dev/null)
    if [ -n "$CUR" ] && [ "$CUR" != "$LAST" ]; then
      LAST="$CUR"
      echo "$CUR" > $D/run
      sh $D/run 2>&1 | cat > $D/out
      touch $D/done
      chmod 666 $D/out $D/done
    fi
  fi
  date +%s > $D/hb
  chmod 666 $D/hb $D/run $D/pid 2>/dev/null
  N=$((N+1))
  if [ $((N % 15)) -eq 1 ]; then setprop vendor.sviptables.clear 1 2>/dev/null; fi
  sleep 2
done
) &
echo "daemon v3 started (uid=$(id -u), loop pid $!)"
