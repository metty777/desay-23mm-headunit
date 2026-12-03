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
    static final String DEFAULT_BASE = "http://10.173.95.223:8090/cgi-bin/";   // 本次部署的网关手机（热点网关地址）；/sdcard/c2/base.txt 可覆盖
    static final String HELPER_PKG = "com.autoai.appstore";                    // 心跳广播的接收方（助手）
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
    static final File BRIDGE_HB = new File("/sdcard/c2d/bridge_hb");   // v2 桥自己的心跳，绝不写 HB——HB 是守护循环的心跳，写混了状态就乱了
    static final File NETFIX = new File("/sdcard/c2/netfix");
    static final int DAEMON_VER = 5;

    /**
     * uid 1000 守护脚本（由 prepare() 写到 /sdcard/c2/daemon.sh，在工程模式控制台里 sh 运行）。
     * helper/extract_daemon.py 会把这段字符串原样抽成 bridge/daemon.sh，两处保持一致。
     */
    static final String DAEMON =
        "#!/system/bin/sh\n" +
        "# 守护入口 v5.1：工程模式(uid1000 全功能) 或 守护服务开机静默拉起(uid10046 保活心跳)。双文件：本入口 + daemon_body.sh\n" +
        "#  优先级：uid1000 权威 → 杀掉旧循环接管全功能；uid10046 只在 daemon_hb 冷(>45s)时补一个保活循环（kill 不动 uid1000 循环）\n" +
        "#  无障碍链已删（纯静默，不再自动开工程模式页面）\n" +
        "D=/sdcard/c2d\n" +
        "mkdir -p $D\n" +
        "chmod 777 $D\n" +
        "ME=$(id -u)\n" +
        "P=$(cat $D/pid 2>/dev/null)\n" +
        "if [ \"$ME\" = 1000 ]; then\n" +
        "  if [ -n \"$P\" ] && [ -e /proc/$P ]; then kill -9 $P 2>/dev/null && echo \"killed old loop pid $P\"; fi\n" +
        "  rm -f $D/pid\n" +
        "else\n" +
        "  if [ -n \"$P\" ] && [ -e /proc/$P ]; then\n" +
        "    CL=$(tr '\\0' ' ' < /proc/$P/cmdline 2>/dev/null)\n" +
        "    case \"$CL\" in *daemon_body*) echo \"daemon body already running pid $P\"; exit 0 ;; esac\n" +
        "  fi\n" +
        "  NOW=$(date +%s); HB=$(cat $D/daemon_hb 2>/dev/null)\n" +
        "  if [ -n \"$HB\" ] && [ $((NOW - HB)) -lt 45 ]; then echo \"daemon heartbeat fresh ($((NOW - HB))s ago)\"; exit 0; fi\n" +
        "  rm -f $D/pid\n" +
        "fi\n" +
        "setsid sh /sdcard/c2/daemon_body.sh < /dev/null > /dev/null 2>&1 &\n" +
        "sleep 1\n" +
        "NP=$(cat $D/pid 2>/dev/null)\n" +
        "echo \"daemon started (uid=$ME, body pid $NP)\"\n";

    static final String DAEMON_BODY =
        "#!/system/bin/sh\n" +
        "# 守护循环体 v5.1：由入口 setsid 拉起。uid=1000 全功能（防火墙自愈/netfix/cmd2）；其它 uid 纯保活心跳\n" +
        "D=/sdcard/c2d\n" +
        "C=/sdcard/c2/cmd2\n" +
        "F=/sdcard/c2/netfix\n" +
        "echo $$ > $D/pid\n" +
        "chmod 666 $D/pid\n" +
        "IS1000=0\n" +
        "[ \"$(id -u)\" = 1000 ] && IS1000=1\n" +
        "# fw：重新触发 init 的 firewall_clear（uid1000 才有权限）。属性值不变时 init 不会触发，所以先 0 后 1\n" +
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
        "if [ $IS1000 = 1 ]; then\n" +
        "  fw\n" +
        "  setprop debug.avalon.ver 5\n" +
        "fi\n" +
        "while true; do\n" +
        "  if [ $IS1000 = 1 ]; then\n" +
        "    if [ -f $F ]; then\n" +
        "      rm -f $F\n" +
        "      fw\n" +
        "      setprop debug.avalon.net $(probe)\n" +
        "    fi\n" +
        "    if [ -f $C ]; then\n" +
        "      CUR=$(cat $C 2>/dev/null)\n" +
        "      if [ -n \"$CUR\" ] && [ \"$CUR\" != \"$LAST\" ]; then\n" +
        "        LAST=\"$CUR\"\n" +
        "        echo \"$CUR\" > $D/run\n" +
        "        sh $D/run 2>&1 | cat > $D/out\n" +
        "        touch $D/done\n" +
        "        chmod 666 $D/out $D/done\n" +
        "      fi\n" +
        "    fi\n" +
        "    date +%s > $D/daemon_hb\n" +
        "    date +%s > $D/hb\n" +
        "    chmod 666 $D/daemon_hb $D/hb $D/run $D/pid 2>/dev/null\n" +
        "    N=$((N+1))\n" +
        "    if [ $((N % 15)) -eq 1 ]; then\n" +
        "      ( R=$(probe); if [ \"$R\" != \"1\" ]; then fw; fi; setprop debug.avalon.net $R ) >/dev/null 2>&1 &\n" +
        "    fi\n" +
        "    if [ $((N % 5)) -eq 1 ]; then setprop debug.avalon.hb $(date +%s); fi\n" +
        "    sleep 2\n" +
        "  else\n" +
        "    date +%s > $D/daemon_hb\n" +
        "    chmod 666 $D/daemon_hb $D/pid 2>/dev/null\n" +
        "    sleep 5\n" +
        "  fi\n" +
        "done\n";

    static void prepare() throws IOException {
        File d = new File("/sdcard/c2");
        d.mkdirs();
        FileOutputStream fo = new FileOutputStream(new File(d, "daemon.sh"));
        fo.write(DAEMON.getBytes("UTF-8"));
        fo.close();
        fo = new FileOutputStream(new File(d, "daemon_body.sh"));
        fo.write(DAEMON_BODY.getBytes("UTF-8"));
        fo.close();
    }

    /** 静默拉起守护循环（绝不弹任何界面）。daemon_hb 新鲜(<90s)就不动；否则重写脚本并后台 exec。
     *  uid 跟随调用者：系统环境(uid1000，如工程模式) = 全功能；守护服务开机拉起(uid10046) = 保活心跳。 */
    static void ensureDaemon(Context ctx) {
        try {
            long age = BridgeHttp.daemonHbAge();
            if (age >= 0 && age < 90) return;
            prepare();
            new Thread(new Runnable() { public void run() {
                String out = BridgeLoop.execSh("id -u; sh /sdcard/c2/daemon.sh", 20000);
                Beacon.send("ensureDaemon: " + out.trim());
            }}).start();
        } catch (Throwable t) { Beacon.send("ensureDaemon ex=" + t); }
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
        // 守护循环静默拉起：daemon_hb 冷了就后台 exec 守护脚本（uid10046 = 保活心跳模式；绝不弹界面）
        ensureDaemon(this);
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

/** 主循环 v2：取命令 → 本应用直接执行（不再依赖 uid 1000 守护脚本）→ 立即回传输出。
 *  v1 的缺陷：执行要靠 /sdcard/c2/daemon.sh 的守护循环，车机重启后守护不在，取件员就傻等 60 分钟。
 *  v2：Runtime.exec 自己跑（装应用/dumpsys/am/pm/logcat 都够用），90 秒超时防卡死。
 *  uid 1000 才能做的事（setprop 清防火墙）留给工程模式控制台手动做，不值得为它养一个易死的守护。 */
class BridgeLoop implements Runnable {
    private final Context ctx;
    static int staleTick = 0;
    static int daemonTick = 0;
    static long lastHb = 0;
    // 候选网关地址：base.txt 覆盖值优先，轮询失败自动切到内置默认（手机热点 IP 变了也能自愈）
    static final String[] CANDIDATES = { BridgeService.BASE, BridgeService.DEFAULT_BASE };
    static int curBase = 0;
    static boolean basePersisted = false;
    BridgeLoop(Context ctx) { this.ctx = ctx; }
    @Override public void run() {
        Beacon.send("bridge loop v2 start (direct exec, base=" + CANDIDATES[curBase] + ")");
        while (true) {
            try {
                long hb = BridgeHttp.heartbeatAge();
                if ((hb < 0 || hb > 120) && (staleTick++ % 15) == 0)
                    Beacon.send("daemon heartbeat stale " + hb + "s (v2: commands exec in-app, daemon optional)");
                // 静默守护自愈（v18.1，接替已删除的无障碍看门狗）：daemon_hb 冷 >120s → 静默重拉循环体。
                // 约 30 秒查一次；uid1000 全功能循环活着时 daemon_hb 也新鲜，不会重复拉
                if ((daemonTick++ % 20) == 19) {
                    long dAge = BridgeHttp.daemonHbAge();
                    if (dAge < 0 || dAge > 120) BridgeService.ensureDaemon(ctx);
                }
                String cmd = BridgeHttp.http(CANDIDATES[curBase] + "cmd", null, 4000);
                if (cmd == null) {
                    // 轮询失败 → 立刻切到下一个候选地址
                    int nxt = (curBase + 1) % CANDIDATES.length;
                    if (nxt != curBase) { Beacon.send("poll fail, base failover -> " + CANDIDATES[nxt]); curBase = nxt; }
                } else {
                    persistBase(CANDIDATES[curBase]);
                    // 轮询成功就刷新心跳：文件（uid1000 守护脚本兼容）+ 广播（助手 targetSdk30 分区存储读不到文件，只能收广播）
                    if (System.currentTimeMillis() - lastHb > 10000) {
                        lastHb = System.currentTimeMillis();
                        touchHb();
                        sendHb(ctx);
                    }
                }
                if (cmd != null && !cmd.trim().isEmpty()) {
                    Beacon.send("bridge got cmd: " + (cmd.length() > 80 ? cmd.substring(0, 80) : cmd));
                    long t0 = System.currentTimeMillis();
                    String out;
                    // startpkg <包名>：以应用身份 startActivity。shell am start 会死于 assertPackageMatchesCallingUid
                    //（uid10046 exec 的 am 带 calling package=com.android.shell，与 uid 不匹配），必须应用自己调
                    if (cmd.startsWith("startpkg ")) {
                        String pkg = cmd.substring(9).trim();
                        try {
                            Intent li = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
                            if (li == null) {
                                out = "no launch intent: " + pkg;
                            } else {
                                li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                ctx.startActivity(li);
                                out = "launched " + pkg;
                                Beacon.send("startpkg launched " + pkg);
                            }
                        } catch (Throwable t) { out = "launch ex " + t; }
                    } else if (cmd.startsWith("shstart ")) {
                        // shstart <路径>：后台 setsid 跑脚本不阻塞轮询（execSh 长驻命令会占住桥）
                        String script = cmd.substring(8).trim();
                        try {
                            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", "setsid sh " + script + " < /dev/null > /dev/null 2>&1 &"});
                            p.waitFor();
                            out = "shstart ok: " + script;
                        } catch (Throwable t) { out = "shstart ex " + t; }
                    } else {
                        out = execSh(cmd, 90000);
                    }
                    if (out == null || out.isEmpty()) out = "(no output; took " + (System.currentTimeMillis() - t0) + "ms)";
                    BridgeHttp.http(BridgeService.BASE + "out", out, 15000);
                    Beacon.send("bridge sent out " + out.length() + "B");
                }
                Thread.sleep(1500);
            } catch (Throwable t) {
                try { Thread.sleep(3000); } catch (Exception ignore) {}
            }
        }
    }
    /** 连通成功后把当前网关地址固化到 /sdcard/c2/base.txt（一次进程只写一次；地址没变不写） */
    static void persistBase(String base) {
        if (basePersisted) return;
        try {
            File d = new File("/sdcard/c2");
            if (!d.isDirectory()) d.mkdirs();
            File f = new File(d, "base.txt");
            String cur;
            try { cur = BridgeHttp.read(f); } catch (Throwable t) { cur = ""; }
            String want = base.endsWith("/") ? base : base + "/";
            if (!want.equals(cur)) {
                java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                fo.write(want.getBytes("UTF-8"));
                fo.close();
                Beacon.send("base.txt -> " + want);
            }
            basePersisted = true;
        } catch (Throwable ignore) {}
    }
    /** 应用间广播心跳：com.avalon.HB → com.autoai.appstore，胶囊据此显示"守护运行中 Xs" */
    static void sendHb(Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent("com.avalon.HB");
            i.setPackage(BridgeService.HELPER_PKG);
            i.putExtra("t", System.currentTimeMillis() / 1000);
            ctx.sendBroadcast(i);
        } catch (Throwable ignore) {}
    }
    /** v2 桥活着的心跳：写 epoch 秒到 bridge_hb（独立文件！/sdcard/c2d/hb 属于守护循环，写混了状态就乱了） */
    static void touchHb() {
        try {
            File d = new File("/sdcard/c2d");
            if (!d.isDirectory()) d.mkdirs();
            java.io.FileOutputStream f = new java.io.FileOutputStream(BridgeService.BRIDGE_HB, false);
            f.write(String.valueOf(System.currentTimeMillis() / 1000).getBytes("UTF-8"));
            f.close();
        } catch (Throwable ignore) {}
    }
    /** 以本应用身份执行 shell 脚本，合并 stdout/stderr，timeoutMs 后强杀 */
    static String execSh(String script, long timeoutMs) {
        Process p = null;
        ExecReader rd = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("sh", "-c", script);
            pb.redirectErrorStream(true);
            p = pb.start();
            rd = new ExecReader(p);
            rd.start();
            boolean ok = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            rd.join(1500);
            String s = rd.text();
            if (!ok) { p.destroy(); s = s + "\n(killed after " + timeoutMs + "ms)"; }
            return s;
        } catch (Throwable t) {
            return "(exec failed: " + t + ")";
        } finally {
            try { if (p != null) p.destroy(); } catch (Throwable ignore) {}
        }
    }
}
/** 读子进程输出流到缓冲（具名类：本项目编译链不啃匿名类） */
class ExecReader extends Thread {
    private final Process p;
    private final java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
    ExecReader(Process p) { this.p = p; setDaemon(true); }
    @Override public void run() {
        try {
            java.io.InputStream in = p.getInputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        } catch (Throwable ignore) {}
    }
    String text() {
        try { return b.toString("UTF-8"); } catch (Throwable t) { return ""; }
    }
}
/** HTTP 收发与守护心跳读取（v1 遗留工具，v2 桥仍用于取命令/回传输出） */
class BridgeHttp {
    static long heartbeatAge() {
        // v17：优先读守护专属心跳 daemon_hb（v5 循环体写）。/sdcard/c2d/hb 被旧版循环/未知进程每秒冒写，
        // 会骗过看门狗，只做兜底（UI 状态灯用；看门狗走 daemonHbAge()）
        long v = hbAgeOf("/sdcard/c2d/daemon_hb");
        if (v < 0) v = hbAgeOf("/sdcard/c2d/hb");
        return v;
    }
    /** 看门狗专用：只认 daemon_hb。hb 有冒写风险，兜底逻辑会让守护死了也看不出来 */
    static long daemonHbAge() {
        return hbAgeOf("/sdcard/c2d/daemon_hb");
    }
    private static long hbAgeOf(String path) {
        try {
            FileInputStream in = new FileInputStream(path);
            byte[] b = new byte[64]; int n = in.read(b); in.close();
            if (n <= 0) return -1;
            long hb = Long.parseLong(new String(b, 0, n).trim());
            return (System.currentTimeMillis() - hb * 1000L) / 1000;
        } catch (Exception e) { return -1; }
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
