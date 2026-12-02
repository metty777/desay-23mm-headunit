#!/system/bin/sh
# 车机 uid 1000 守护循环 v4：只读 /sdcard/c2/cmd2（内容变化才执行）；输出写到自己建的 /sdcard/c2d
#  v4：① 防火墙改为"探测 + 开关切换"：属性已经是 1 时再 setprop 不会触发 init 的 firewall_clear，
#         所以每 30 秒探测一次外网，不通就先设 0 再设 1 重新清规则；启动时也清一次
#      ② 状态发布到系统属性（助手界面读）：debug.avalon.hb 心跳、debug.avalon.net 外网探测、debug.avalon.ver 版本
#      ③ /sdcard/c2/netfix 标记（助手界面"修复网络"）→ 2 秒内重新关防火墙
#  v3：① 心跳 2 秒一跳 ② 命令输出经管道再落盘（cmd 工具不能把 FUSE 文件交给 system_server）
#       ③ 防重复：有 pid 文件时看进程还在不在；没有 pid 文件(旧 v2 循环)时看心跳 45 秒内有没有跳
D=/sdcard/c2d
C=/sdcard/c2/cmd2
F=/sdcard/c2/netfix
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
# fw：重新触发 init 的 firewall_clear（root 跑 iptables_clean 把规则全清掉）。属性值不变时 init 不会触发，所以先 0 后 1
fw() { setprop vendor.sviptables.clear 0 2>/dev/null; setprop vendor.sviptables.clear 1 2>/dev/null; setprop debug.avalon.fwt $(date +%s); }
# probe：外网探测，通返回 1。防火墙开着时 SYN 被丢，curl 会等到超时（4 秒）
probe() {
  if command -v curl >/dev/null 2>&1; then
    CODE=$(curl -m 4 -s -o /dev/null -w '%{http_code}' http://connect.rom.miui.com/generate_204 2>/dev/null)
    if [ "$CODE" != "204" ]; then CODE=$(curl -m 4 -s -o /dev/null -w '%{http_code}' http://www.qq.com/ 2>/dev/null); fi
    case "$CODE" in 204|200|301|302) echo 1;; *) echo 0;; esac
  else
    nc -w 4 www.qq.com 80 </dev/null >/dev/null 2>&1 && echo 1 || echo 0
  fi
}
LAST=''; N=0
fw
setprop debug.avalon.ver 4
while true; do
  if [ -f $F ]; then
    rm -f $F
    fw
    setprop debug.avalon.net $(probe)
  fi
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
  if [ $((N % 15)) -eq 1 ]; then
    ( R=$(probe); if [ "$R" != "1" ]; then fw; fi; setprop debug.avalon.net $R ) >/dev/null 2>&1 &
  fi
  if [ $((N % 5)) -eq 1 ]; then setprop debug.avalon.hb $(date +%s); fi
  sleep 2
done
) &
echo "daemon v4 started (uid=$(id -u), loop pid $!)"
