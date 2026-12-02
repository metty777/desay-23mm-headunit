package com.avalon.helper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.provider.Settings;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;

/**
 * 车机侧桥接服务（只装在"守护服务"com.avalon.puller 里，targetSdk 22 自带存储权限）。约定：
 *   /sdcard/c2/cmd2   ← 本服务写（守护服务建的目录），内容每次不同；守护循环只读它
 *   /sdcard/c2d/out   ← 守护循环(uid 1000)写命令输出；/sdcard/c2d/done 标记完成；/sdcard/c2d/hb 心跳
 *   /sdcard/c2/netfix ← 助手界面点"修复网络"时写这个标记，守护循环 2 秒内重新关闭防火墙
 * 守护脚本的状态通过系统属性发布（助手界面读取）：debug.avalon.hb 心跳、debug.avalon.net 外网探测、debug.avalon.ver 版本
 */
public class BridgeService extends Service {
    static final String DEFAULT_BASE = "http://192.168.43.1:8090/cgi-bin/";   // 网关手机在热点上的地址，构建前改成你的
    static final String BASE = resolveBase();
    /** 手机地址可在运行时覆盖：把 URL 写进 /sdcard/c2/base.txt（守护进程或电脑放进去） */
    static String resolveBase() {
        try {
            File f = new File("/sdcard/c2/base.txt");
            if (f.isFile()) { byte[] b = new byte[(int) f.length()]; FileInputStream in = new FileInputStream(f); int n = in.read(b); in.close();
                String s = new String(b, 0, Math.max(0, n), "UTF-8").trim(); if (s.startsWith("http")) return s.endsWith("/") ? s : s + "/"; }
        } catch (Throwable ignore) {}
        return DEFAULT_BASE;
    }
    static final File CMD = new File("/sdcard/c2/cmd2");
    static final File OUT = new File("/sdcard/c2d/out");
    static final File DONE = new File("/sdcard/c2d/done");
    static final File HB = new File("/sdcard/c2d/hb");
    static final File NETFIX = new File("/sdcard/c2/netfix");
    static final int DAEMON_VER = 4;

    /**
     * uid 1000 守护脚本（由 prepare() 写到 /sdcard/c2/daemon.sh，在工程模式控制台里 sh 运行）。
     * helper/extract_daemon.py 会把这段字符串原样抽成 bridge/daemon.sh，两处保持一致。
     */
    static final String DAEMON =
        "#!/system/bin/sh\n" +
        "# 车机 uid 1000 守护循环 v4：只读 /sdcard/c2/cmd2（内容变化才执行）；输出写到自己建的 /sdcard/c2d\n" +
        "#  v4：① 防火墙改为\"探测 + 开关切换\"：属性已经是 1 时再 setprop 不会触发 init 的 firewall_clear，\n" +
        "#         所以每 30 秒探测一次外网，不通就先设 0 再设 1 重新清规则；启动时也清一次\n" +
        "#      ② 状态发布到系统属性（助手界面读）：debug.avalon.hb 心跳、debug.avalon.net 外网探测、debug.avalon.ver 版本\n" +
        "#      ③ /sdcard/c2/netfix 标记（助手界面\"修复网络\"）→ 2 秒内重新关防火墙\n" +
        "#  v3：① 心跳 2 秒一跳 ② 命令输出经管道再落盘（cmd 工具不能把 FUSE 文件交给 system_server）\n" +
        "#       ③ 防重复：有 pid 文件时看进程还在不在；没有 pid 文件(旧 v2 循环)时看心跳 45 秒内有没有跳\n" +
        "D=/sdcard/c2d\n" +
        "C=/sdcard/c2/cmd2\n" +
        "F=/sdcard/c2/netfix\n" +
        "mkdir -p $D\n" +
        "chmod 777 $D\n" +
        "P=$(cat $D/pid 2>/dev/null)\n" +
        "if [ -n \"$P\" ]; then\n" +
        "  if [ -e /proc/$P ] && grep -q daemon /proc/$P/cmdline 2>/dev/null; then echo \"daemon already running pid $P\"; exit 0; fi\n" +
        "else\n" +
        "  NOW=$(date +%s); HB=$(cat $D/hb 2>/dev/null)\n" +
        "  if [ -n \"$HB\" ] && [ $((NOW - HB)) -lt 45 ]; then echo \"daemon already alive (hb $((NOW - HB))s ago)\"; exit 0; fi\n" +
        "fi\n" +
        "(\n" +
        "echo $(sh -c 'echo $PPID') > $D/pid\n" +
        "# fw：重新触发 init 的 firewall_clear（root 跑 iptables_clean 把规则全清掉）。属性值不变时 init 不会触发，所以先 0 后 1\n" +
        "fw() { setprop vendor.sviptables.clear 0 2>/dev/null; setprop vendor.sviptables.clear 1 2>/dev/null; setprop debug.avalon.fwt $(date +%s); }\n" +
        "# probe：外网探测，通返回 1。防火墙开着时 SYN 被丢，curl 会等到超时（4 秒）\n" +
        "probe() {\n" +
        "  if command -v curl >/dev/null 2>&1; then\n" +
        "    CODE=$(curl -m 4 -s -o /dev/null -w '%{http_code}' http://connect.rom.miui.com/generate_204 2>/dev/null)\n" +
        "    if [ \"$CODE\" != \"204\" ]; then CODE=$(curl -m 4 -s -o /dev/null -w '%{http_code}' http://www.qq.com/ 2>/dev/null); fi\n" +
        "    case \"$CODE\" in 204|200|301|302) echo 1;; *) echo 0;; esac\n" +
        "  else\n" +
        "    nc -w 4 www.qq.com 80 </dev/null >/dev/null 2>&1 && echo 1 || echo 0\n" +
        "  fi\n" +
        "}\n" +
        "LAST=''; N=0\n" +
        "fw\n" +
        "setprop debug.avalon.ver " + DAEMON_VER + "\n" +
        "while true; do\n" +
        "  if [ -f $F ]; then\n" +
        "    rm -f $F\n" +
        "    fw\n" +
        "    setprop debug.avalon.net $(probe)\n" +
        "  fi\n" +
        "  if [ -f $C ]; then\n" +
        "    CUR=$(cat $C 2>/dev/null)\n" +
        "    if [ -n \"$CUR\" ] && [ \"$CUR\" != \"$LAST\" ]; then\n" +
        "      LAST=\"$CUR\"\n" +
        "      echo \"$CUR\" > $D/run\n" +
        "      sh $D/run 2>&1 | cat > $D/out\n" +
        "      touch $D/done\n" +
        "      chmod 666 $D/out $D/done\n" +
        "    fi\n" +
        "  fi\n" +
        "  date +%s > $D/hb\n" +
        "  chmod 666 $D/hb $D/run $D/pid 2>/dev/null\n" +
        "  N=$((N+1))\n" +
        "  if [ $((N % 15)) -eq 1 ]; then\n" +
        "    ( R=$(probe); if [ \"$R\" != \"1\" ]; then fw; fi; setprop debug.avalon.net $R ) >/dev/null 2>&1 &\n" +
        "  fi\n" +
        "  if [ $((N % 5)) -eq 1 ]; then setprop debug.avalon.hb $(date +%s); fi\n" +
        "  sleep 2\n" +
        "done\n" +
        ") &\n" +
        "echo \"daemon v" + DAEMON_VER + " started (uid=$(id -u), loop pid $!)\"\n";

    static void enableAccessibility(Context ctx) {
        try {
            if (ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return;
            String comp = ctx.getPackageName() + "/com.avalon.helper.AutoService";
            String cur = Settings.Secure.getString(ctx.getContentResolver(), "enabled_accessibility_services");
            if (cur == null || !cur.contains(comp)) {
                String val = (cur == null || cur.isEmpty() || "null".equals(cur)) ? comp : cur + ":" + comp;
                Settings.Secure.putString(ctx.getContentResolver(), "enabled_accessibility_services", val);
            }
            if (Settings.Secure.getInt(ctx.getContentResolver(), "accessibility_enabled", 0) != 1) {
                Settings.Secure.putInt(ctx.getContentResolver(), "accessibility_enabled", 1);
            }
            Beacon.send("a11y set: " + Settings.Secure.getString(ctx.getContentResolver(), "enabled_accessibility_services"));
        } catch (Throwable t) { Beacon.send("a11y enable ex=" + t); }
    }

    static void prepare() throws IOException {
        File d = new File("/sdcard/c2");
        d.mkdirs();
        FileOutputStream fo = new FileOutputStream(new File(d, "daemon.sh"));
        fo.write(DAEMON.getBytes("UTF-8"));
        fo.close();
    }

    /** 写一个标记文件让守护循环处理（守护服务有存储权限，助手包没有） */
    static void flag(File f) throws IOException {
        File d = f.getParentFile();
        if (d != null) d.mkdirs();
        FileOutputStream fo = new FileOutputStream(f);
        fo.write(String.valueOf(System.currentTimeMillis()).getBytes("UTF-8"));
        fo.close();
    }

    /** 直接把一条命令交给守护循环执行（格式与 BridgeLoop 下发的一致：首行时间戳保证内容每次不同） */
    static void runCommand(String cmd) throws IOException {
        FileOutputStream fo = new FileOutputStream(CMD);
        fo.write(("# " + System.currentTimeMillis() + "\n" + cmd).getBytes("UTF-8"));
        fo.close();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    static int loopCount = 0;

    @Override public void onCreate() {
        super.onCreate();
        // 新装的应用立即加白名单：车机管家每 10 秒清一次非白名单包，沙发管家装的软件活不过一轮。
        // PACKAGE_ADDED 只投给"正在运行时动态注册"的接收器（Android 8+ 清单接收器收不到），所以挂在这个常驻服务上。
        try {
            IntentFilter f = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
            f.addDataScheme("package");
            registerReceiver(new PkgAddedReceiver(this), f);
            Beacon.send("bridge: PACKAGE_ADDED receiver registered");
        } catch (Throwable t) { Beacon.send("bridge register PACKAGE_ADDED ex=" + t); }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Beacon.send("bridge service onStartCommand");
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && android.os.Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel("bridge", "命令桥", NotificationManager.IMPORTANCE_MIN));
            }
            Notification n = new Notification.Builder(this, "bridge").setSmallIcon(android.R.drawable.ic_menu_manage)
                    .setContentTitle("Avalon 车机助手").setContentText("后台守护中：新装应用自动加白名单").build();
            startForeground(2, n);
            Beacon.send("bridge startForeground ok");
        } catch (Throwable e) { Beacon.send("bridge startForeground ex=" + e); }
        // 有 WRITE_SECURE_SETTINGS（cmd package grant 授予）时自己打开无障碍服务：
        // 车机上 uid 1000 跑 `cmd settings put secure` 会因 calling package 为 null 抛 NPE，所以由应用自己写
        enableAccessibility(this);
        // 每次 startService 都会进来一次：只允许一个轮询线程，否则同一条命令会被重复下发
        synchronized (BridgeService.class) {
            if (loopCount++ > 0) { Beacon.send("bridge loop already running (" + loopCount + ")"); return START_STICKY; }
        }
        new Thread(new BridgeLoop(this)).start();
        return START_STICKY;
    }
}

/** 新装包 → 立刻加进车机管家白名单（receiver 里不能 bindService，所以转给后台线程做） */
class PkgAddedReceiver extends android.content.BroadcastReceiver {
    private final Context ctx;
    PkgAddedReceiver(Context ctx) { this.ctx = ctx; }
    @Override public void onReceive(Context c, Intent intent) {
        if (intent == null || !Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction())) return;
        if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
        android.net.Uri u = intent.getData();
        if (u == null) return;
        final String pkg = u.getSchemeSpecificPart();
        Beacon.send("pkg added " + pkg + " → auto whitelist");
        new Thread(new AutoWl(ctx.getApplicationContext(), pkg)).start();
    }
}

class AutoWl implements Runnable {
    private final Context ctx;
    private final String pkg;
    AutoWl(Context ctx, String pkg) { this.ctx = ctx; this.pkg = pkg; }
    @Override public void run() {
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, 0);
            int flags = pi.applicationInfo.flags;
            boolean sys = (flags & (android.content.pm.ApplicationInfo.FLAG_SYSTEM | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            if (sys) { Beacon.send("auto wl skip system " + pkg); return; }
            ArrayList<String> list = new ArrayList<>();
            list.add(pkg);
            Wl.add(ctx, list, new FileSink(ctx), null);
        } catch (Throwable t) { Beacon.send("auto wl ex " + pkg + " " + t); }
    }
}

/** 主循环：取命令 → 写 cmd2 → 等守护循环的 done → 读 out → 回传 */
class BridgeLoop implements Runnable {
    private final Context ctx;
    BridgeLoop(Context ctx) { this.ctx = ctx; }
    @Override public void run() {
        Beacon.send("bridge loop start");
        BridgeService.DONE.delete(); BridgeService.OUT.delete();
        while (true) {
            try {
                long hb = heartbeatAge();
                if (hb > 120) Beacon.send("daemon heartbeat stale " + hb + "s");
                String cmd = http(BridgeService.BASE + "cmd", null, 4000);
                if (cmd != null && !cmd.trim().isEmpty()) {
                    // 残留的 done/out（上一条命令在桥没等的时候才被执行完）会让本条命令读到别人的输出：
                    // 每次下发前先清掉，再只认下发之后才出现的 done
                    BridgeService.DONE.delete(); BridgeService.OUT.delete();
                    long written = System.currentTimeMillis() - 3000;
                    String text = "# " + System.currentTimeMillis() + "\n" + cmd;
                    write(BridgeService.CMD, text);
                    Beacon.send("bridge got cmd: " + (cmd.length() > 80 ? cmd.substring(0, 80) : cmd) + " | hb=" + hb + "s");
                    long t0 = System.currentTimeMillis();
                    String out = null;
                    while (System.currentTimeMillis() - t0 < 3600000) {
                        if (BridgeService.DONE.exists() && BridgeService.DONE.lastModified() >= written) {
                            Thread.sleep(200);
                            out = read(BridgeService.OUT);
                            BridgeService.DONE.delete(); BridgeService.OUT.delete();
                            break;
                        }
                        // 守护循环在命令写入之后还在跳心跳（活着），却 15 秒内没有执行它：多半是守护刚重启、命令丢了，别傻等 60 分钟
                        // （守护正在执行上一条长命令时心跳会停，这种情况不算，继续等）
                        if (System.currentTimeMillis() - t0 > 15000 && BridgeService.HB.lastModified() >= written + 2000) {
                            out = "(daemon alive but did not pick up the command within 15s; daemon restarted?)";
                            break;
                        }
                        Thread.sleep(600);
                    }
                    if (out == null) out = "(no done within 60 min; daemon alive? hb=" + heartbeatAge() + "s)";
                    http(BridgeService.BASE + "out", out, 15000);
                    Beacon.send("bridge sent out " + out.length() + "B");
                }
                Thread.sleep(1500);
            } catch (Throwable t) {
                try { Thread.sleep(3000); } catch (Exception ignore) {}
            }
        }
    }
    static long heartbeatAge() {
        try {
            FileInputStream in = new FileInputStream(BridgeService.HB);
            byte[] b = new byte[64]; int n = in.read(b); in.close();
            if (n <= 0) return 999999;
            long hb = Long.parseLong(new String(b, 0, n).trim());
            return (System.currentTimeMillis() - hb * 1000L) / 1000;
        } catch (Exception e) { return 999999; }
    }
    static void write(File f, String s) throws Exception {
        FileOutputStream fo = new FileOutputStream(f); fo.write(s.getBytes("UTF-8")); fo.close();
    }
    static String read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream2 b = new ByteArrayOutputStream2();
        byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        in.close();
        return new String(b.buf(), 0, b.size(), "UTF-8");
    }
    static String http(String url, String body, int timeout) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(timeout); c.setReadTimeout(timeout);
            if (body != null) {
                c.setRequestMethod("POST"); c.setDoOutput(true);
                byte[] b = body.getBytes("UTF-8");
                c.setFixedLengthStreamingMode(b.length);
                OutputStream os = c.getOutputStream(); os.write(b); os.close();
            }
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (is == null) return null;
            ByteArrayOutputStream2 b = new ByteArrayOutputStream2();
            byte[] buf = new byte[8192]; int n;
            while ((n = is.read(buf)) > 0) b.write(buf, 0, n);
            is.close();
            return new String(b.buf(), 0, b.size(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally { if (c != null) c.disconnect(); }
    }
}

/** 最小字节数组输出流 */
class ByteArrayOutputStream2 extends java.io.OutputStream {
    private byte[] buf = new byte[8192]; private int count = 0;
    @Override public void write(int b) { if (count == buf.length) buf = java.util.Arrays.copyOf(buf, buf.length * 2); buf[count++] = (byte) b; }
    @Override public void write(byte[] b, int off, int len) { if (count + len > buf.length) buf = java.util.Arrays.copyOf(buf, Math.max(buf.length * 2, count + len)); System.arraycopy(b, off, buf, count, len); count += len; }
    int size() { return count; }
    byte[] buf() { return buf; }
}
