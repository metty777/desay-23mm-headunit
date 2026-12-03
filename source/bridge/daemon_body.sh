#!/system/bin/sh
# 守护循环体 v5.1：由入口 setsid 拉起。uid=1000 全功能（防火墙自愈/netfix/cmd2）；其它 uid 纯保活心跳
D=/sdcard/c2d
C=/sdcard/c2/cmd2
F=/sdcard/c2/netfix
echo $$ > $D/pid
chmod 666 $D/pid
IS1000=0
[ "$(id -u)" = 1000 ] && IS1000=1
# fw：重新触发 init 的 firewall_clear（uid1000 才有权限）。属性值不变时 init 不会触发，所以先 0 后 1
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
if [ $IS1000 = 1 ]; then
  fw
  setprop debug.avalon.ver 5
fi
while true; do
  if [ $IS1000 = 1 ]; then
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
    date +%s > $D/daemon_hb
    date +%s > $D/hb
    chmod 666 $D/daemon_hb $D/hb $D/run $D/pid 2>/dev/null
    N=$((N+1))
    if [ $((N % 15)) -eq 1 ]; then
      ( R=$(probe); if [ "$R" != "1" ]; then fw; fi; setprop debug.avalon.net $R ) >/dev/null 2>&1 &
    fi
    if [ $((N % 5)) -eq 1 ]; then setprop debug.avalon.hb $(date +%s); fi
    sleep 2
  else
    date +%s > $D/daemon_hb
    chmod 666 $D/daemon_hb $D/pid 2>/dev/null
    sleep 5
  fi
done
