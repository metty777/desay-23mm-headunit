package com.avalon.helper;

import android.app.Activity;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.BroadcastReceiver.PendingResult;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Avalon 车机助手（德赛 23MM 平台）—— 小白友好版
 *
 *  页面 1「应用」：车机上所有能打开的应用，大图标宫格（我装的在前、车机自带在后）；点一下打开，长按出菜单（加白名单 / 应用信息 / 卸载）
 *  页面 2「工具」：防秒删、去沙发管家装应用、修复网络、加白名单、工程模式、安装 APK、守护服务、帮助
 *  页面 3「日志」：运行日志 + 高级功能（手动包名加白名单、上传文件）
 *  顶部状态栏：网络是否通、守护进程（uid 1000）是否在跑、防秒删开关
 *
 *  机制：
 *   1) 车机管家每 10 秒把"非系统且不在白名单"的应用静默卸载。两道保险：
 *      a. 「防秒删」= 给车机管家发 com.desaysv.vehicle_monitor.debug (debug=false)，它的卸载开关就关了（仅内存，车机管家进程重启后恢复，所以每次打开助手都会重发）
 *      b. 新装应用 → PACKAGE_ADDED → 立刻调用 WhiteAppsService.addWhiteApp（本页面 + 守护服务的常驻服务都会做）
 *   2) 冷启动后 OEM 防火墙（iptables 默认 OUTPUT DROP）默认开启，所有第三方应用都"没网"。守护进程负责关它；
 *      「修复网络」= 让守护服务写 /sdcard/c2/netfix 标记，守护循环 2 秒内重新关闭防火墙并探测外网。
 */
public class MainActivity extends Activity implements Sink {
    static final String TAG = "AvalonHelper";
    static final String VM_PKG = "com.desaysv.vehiclemonitor";
    static final String VM_ACTION = "vehiclemonitor.aidl.WHITE_APPS_SERVICE";
    static final String VM_DESC = "com.desaysv.vehiclemonitor.aidl.WhiteAppsRemote";
    /** 车机管家的"调试模式"广播：extra debug=false → MasterServices 不再卸载非白名单应用（它自己的隐藏入口连点 8 下发的就是这个） */
    static final String VM_DEBUG_ACTION = "com.desaysv.vehicle_monitor.debug";
    static final String SHAFA = "com.shafa.market";
    static final String SHAFA_HD = "com.shafa.markethd";
    static final String JIAKECHONG = "com.nenya.jiakechong";
    static final String PULLER_PKG = "com.avalon.puller";
    /** 让守护服务把命令桥服务（带"新装应用自动白名单"的接收器）拉起来，不弹界面 */
    static final String ACTION_WAKE = "com.avalon.puller.WAKE";
    /** 让守护服务写 /sdcard/c2/netfix 标记 → 守护循环重新关闭防火墙 */
    static final String ACTION_NETFIX = "com.avalon.puller.NETFIX";
    /** 让守护服务把一条命令交给守护循环执行（长按菜单里的"卸载"用） */
    static final String ACTION_CMD = "com.avalon.puller.CMD";
    private static final String ENGMODE_PKG = "com.desaysv.dsvengmode";
    private static final String ENGMODE_MAIN = "com.desaysv.dsvengmode.activity.MainActivity";
    private static final String SESSION_ACTION = "com.avalon.helper.SESSION_STATUS";
    private static final int REQ_PICK_APK = 1;
    private static final int REQ_PICK_UPLOAD = 2;
    static final String PREFS = "avalon", KEY_GUARD = "guard";

    // 配色（深色车机风格）
    static final int C_BG = 0xFF0F1419, C_CARD = 0xFF1A2027, C_CARD2 = 0xFF27313C, C_TEXT = 0xFFE6EDF3, C_SUB = 0xFF8B98A5,
            C_ACCENT = 0xFF3B82F6, C_OK = 0xFF22C55E, C_BAD = 0xFFEF4444, C_WARN = 0xFFF59E0B;

    // ---- 视图 ----
    private LinearLayout tabBar, pageHost, gridHost;
    private TextView[] tabViews = new TextView[3];
    private View[] pages = new View[3];
    private TextView chipNet, chipDaemon, chipGuard, appCount;
    private TextView log;
    private EditText pkgInput, pathInput;
    private ScrollView scroll;
    private final StringBuilder sb = new StringBuilder();
    final Handler ui = new Handler(Looper.getMainLooper());
    private ServiceConnection conn;
    private int sessionId = -1;
    volatile int netState = -1;    // -1 检测中  1 通  0 不通
    int netFail = 0;               // 连续失败次数（偶发超时不算没网）
    volatile boolean netProbing = false;
    private volatile boolean loadingApps = false;
    boolean showAll = false;
    boolean resumed = false;
    private final ArrayList<AppItem> apps = new ArrayList<>();
    private final HashMap<String, Integer> resCache = new HashMap<>();
    private final SessionReceiver sessionReceiver = new SessionReceiver(this);
    private final HbReceiver hbReceiver = new HbReceiver(this);
    volatile long bridgeHbSec = 0;   // 守护服务广播来的桥心跳（epoch 秒）；0 = 还没收到过
    private PkgWatch pkgWatch = null;

    // ================================================================ 生命周期 / 安装会话
    void onSessionStatus(Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        log("安装会话状态 status=" + status + " " + describe(status) + (msg != null ? " msg=" + msg : ""));
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            log("系统要求用户确认 → 拉起确认框");
            if (confirm != null) {
                try { startActivity(confirm); } catch (Exception e) { log("确认框拉起失败: " + e); }
            }
        }
    }

    private static String describe(int s) {
        switch (s) {
            case PackageInstaller.STATUS_SUCCESS: return "SUCCESS";
            case PackageInstaller.STATUS_FAILURE: return "FAILURE";
            case PackageInstaller.STATUS_FAILURE_BLOCKED: return "BLOCKED";
            case PackageInstaller.STATUS_FAILURE_CONFLICT: return "CONFLICT(已装同名/签名不符)";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: return "INCOMPATIBLE";
            case PackageInstaller.STATUS_FAILURE_INVALID: return "INVALID";
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "STORAGE";
            case PackageInstaller.STATUS_FAILURE_TIMEOUT: return "TIMEOUT";
            case PackageInstaller.STATUS_PENDING_USER_ACTION: return "PENDING_USER_ACTION";
            default: return "?";
        }
    }

    @Override protected void onCreate(Bundle b) {
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(Thread.getDefaultUncaughtExceptionHandler()));
        super.onCreate(b);
        int wDp0 = getResources().getConfiguration().screenWidthDp;
        scale = wDp0 >= 1400 ? 1.4f : wDp0 >= 1000 ? 1.2f : 1f;
        boolean puller = PULLER_PKG.equals(getPackageName());
        buildUi();
        registerReceiver(sessionReceiver, new IntentFilter(SESSION_ACTION));
        pkgWatch = new PkgWatch(this);
        try { registerReceiver(pkgWatch, PkgWatch.filter()); } catch (Throwable t) { log("注册应用变更监听失败: " + t); }
        log("uid=" + android.os.Process.myUid() + " pkg=" + getPackageName() + " v" + getVersion());
        Beacon.send("activity v" + getVersion() + " intent=" + getIntent().getAction() + " data=" + getIntent().getData());
        reportInstalled();
        File tl = Wl.logFile(this);
        if (tl.exists()) {
            try (BufferedReader r = new BufferedReader(new FileReader(tl))) { String l; while ((l = r.readLine()) != null) log("  " + l); }
            catch (Exception ignore) {}
        }
        applyGuard();
        if (puller) {
            // 守护服务专属初始化：绝不跑助手专属 UI 逻辑（gridHost/胶囊在极简界面里是 null，一碰就 NPE 闪退）
            try {
                probeStorage();
                ArrayList<String[]> pairs = Uploader.collectTree("/sdcard/fota_dump");
                for (String p : new String[]{"/sdcard/upload"}) if (new File(p).isFile()) pairs.add(new String[]{p, null});
                log("守护服务：待上传 " + pairs.size() + " 个文件");
                long total = 0; for (String[] pr : pairs) total += new File(pr[0]).length();
                Beacon.send("puller files=" + pairs.size() + " bytes=" + total);
                Uploader.pairs(this, pairs, this);
            } catch (Throwable e) { Beacon.send("puller upload ex=" + e); log("自动上传异常: " + e); }
            try { BridgeService.prepare(); Beacon.send("daemon.sh written v" + BridgeService.DAEMON_VER); log("已写入 /sdcard/c2/daemon.sh（守护脚本 v" + BridgeService.DAEMON_VER + "）"); }
            catch (Throwable e) { Beacon.send("prepare ex=" + e); log("写 daemon.sh 失败: " + e); }
            startBridge();
        } else {
            handleIntent(getIntent());
            wakePuller(false, null, null);
            registerReceiver(hbReceiver, new IntentFilter("com.avalon.HB"));
            loadApps(showAll);
        }
    }

    /** 启动守护服务里的命令桥服务（助手包没声明这个服务，会失败并忽略） */
    void startBridge() {
        try { startService(new Intent(this, BridgeService.class)); Beacon.send("bridge service startService ok"); log("已启动命令桥服务（新装应用会自动加白名单）"); }
        catch (Throwable e) { Beacon.send("startService ex=" + e); log("启动命令桥失败: " + e); }
        try {
            List<PackageInfo> pl = getPackageManager().getInstalledPackages(0);
            StringBuilder sb2 = new StringBuilder("installed3p:");
            for (PackageInfo pi : pl) if ((pi.applicationInfo.flags & 9) == 0) sb2.append(' ').append(pi.packageName);
            Beacon.send(sb2.toString()); log(sb2.toString());
        } catch (Throwable e) { Beacon.send("list3p ex=" + e); }
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); handleIntent(i); }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (PULLER_PKG.equals(getPackageName())) return;   // puller 极简界面没有胶囊/网格，不跑助手刷新逻辑
        refreshChips();
        ui.removeCallbacks(statusTick);
        ui.post(statusTick);
        probeNet();
        if (!loadingApps) renderGrid();
    }

    @Override protected void onPause() {
        resumed = false;
        ui.removeCallbacks(statusTick);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (conn != null) { try { unbindService(conn); } catch (Exception ignore) {} conn = null; }
        try { unregisterReceiver(sessionReceiver); } catch (Exception ignore) {}
        try { unregisterReceiver(hbReceiver); } catch (Exception ignore) {}
        if (pkgWatch != null) try { unregisterReceiver(pkgWatch); } catch (Exception ignore) {}
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private final StatusTick statusTick = new StatusTick(this);

    // ================================================================ 小工具
    /** 大屏（车机 1920×720 @160dpi）上把所有尺寸放大，手指才点得中；手机等小屏保持原样 */
    float scale = 1f;
    float uiScale() { return scale; }
    int dp(float v) { return Math.round(v * scale * getResources().getDisplayMetrics().density); }

    /** 按名字取资源 id（两个包名共用一份代码，不依赖编译期 R 类） */
    private int dr(String name) {
        Integer v = resCache.get(name);
        if (v != null) return v;
        int id = getResources().getIdentifier(name, "drawable", getPackageName());
        resCache.put(name, id);
        return id;
    }

    private int mip(String name) { return getResources().getIdentifier(name, "mipmap", getPackageName()); }

    GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusDp * getResources().getDisplayMetrics().density);
        return g;
    }

    /** 可点的卡片背景：平时 C_CARD，按下变亮 */
    StateListDrawable cardBg() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, rounded(C_CARD2, 14));
        s.addState(new int[]{}, rounded(C_CARD, 14));
        return s;
    }

    TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s == null ? "" : s);
        t.setTextSize(sp * scale);
        t.setTextColor(color);
        return t;
    }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = text(s, sp, color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    LinearLayout row() { return box(false); }
    LinearLayout col() { return box(true); }
    LinearLayout box(boolean vertical) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        return l;
    }

    static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    static LinearLayout.LayoutParams lpw(float weight, int h) { return new LinearLayout.LayoutParams(0, h, weight); }
    /** 竖向父布局里的"占满剩余高度" */
    static LinearLayout.LayoutParams lpv() { return new LinearLayout.LayoutParams(-1, 0, 1f); }

    void toast(String s) { try { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); } catch (Throwable ignore) {} }

    /** 读系统属性（先走隐藏 API，不行再 exec getprop） */
    static String prop(String name, String def) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = c.getMethod("get", String.class, String.class);
            Object v = m.invoke(null, name, def);
            if (v != null) return v.toString();
        } catch (Throwable ignore) {}
        try {
            Process p = new ProcessBuilder("getprop", name).redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String s = r.readLine();
            p.waitFor();
            return s == null || s.trim().isEmpty() ? def : s.trim();
        } catch (Throwable t) { return def; }
    }

    private static String readAll(String path) {
        try {
            BufferedReader r = new BufferedReader(new FileReader(path));
            StringBuilder b = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) b.append(l);
            r.close();
            return b.toString();
        } catch (Throwable t) { return ""; }
    }

    boolean installed(String pkg) {
        try { getPackageManager().getPackageInfo(pkg, 0); return true; } catch (Exception e) { return false; }
    }

    // ================================================================ 界面骨架
    private void buildUi() {
        // 守护服务（com.avalon.puller）用专属极简界面：只有状态 + 按钮 + 日志，
        // 不再复用助手的三页宫格（之前两个包长得一模一样，用户分不清谁是谁）
        if (PULLER_PKG.equals(getPackageName())) { buildPullerUi(); return; }
        LinearLayout root = col();
        root.setBackgroundColor(C_BG);
        int pad = dp(18);
        root.setPadding(pad, dp(10), pad, pad);
        setContentView(root);

        root.addView(buildHeader());

        // ---- 标签栏 ----
        tabBar = row();
        tabBar.setPadding(0, 0, 0, dp(10));
        String[] names = {"应用", "工具", "日志"};
        String[] icons = {"ic_tab_apps", "ic_tab_tools", "ic_tab_log"};
        for (int i = 0; i < 3; i++) {
            TextView t = text(names[i], 19, C_TEXT, true);
            t.setGravity(Gravity.CENTER);
            t.setCompoundDrawablesWithIntrinsicBounds(0, dr(icons[i]), 0, 0);
            t.setCompoundDrawablePadding(dp(3));
            t.setPadding(dp(6), dp(8), dp(6), dp(8));
            t.setOnClickListener(new Click(new TabClick(this, i)));
            tabViews[i] = t;
            LinearLayout.LayoutParams p = lpw(1f, -2);
            p.setMargins(i == 0 ? 0 : dp(8), 0, 0, 0);
            tabBar.addView(t, p);
        }
        root.addView(tabBar);

        // ---- 三个页面 ----
        pageHost = col();
        pages[0] = buildAppsPage();
        pages[1] = buildToolsPage();
        pages[2] = buildLogPage();
        for (int i = 0; i < 3; i++) pageHost.addView(pages[i], lpv());
        root.addView(pageHost, lpv());
        showTab(0);
    }

    /** 助手的头部（puller 用专属界面，不会调用这里） */
    private View buildHeader() {
        LinearLayout h = row();
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(0, 0, 0, dp(12));
        ImageView logo = new ImageView(this);
        int mip = mip(PULLER_PKG.equals(getPackageName()) ? "ic_launcher_puller" : "ic_launcher");
        if (mip != 0) logo.setImageResource(mip);
        h.addView(logo, lp(dp(52), dp(52)));
        LinearLayout t = col();
        t.setPadding(dp(12), 0, 0, 0);
        t.addView(text(PULLER_PKG.equals(getPackageName()) ? "Avalon 守护服务" : "Avalon 车机助手", 22, C_TEXT, true));
        t.addView(text("装应用 · 管应用 · 修网络  ·  made by metty", 12, C_SUB));
        h.addView(t, lpw(1f, -2));
        chipNet = chip();
        chipDaemon = chip();
        chipGuard = chip();
        LinearLayout.LayoutParams c1 = lp(-2, -2); c1.leftMargin = dp(6);
        LinearLayout.LayoutParams c2 = lp(-2, -2); c2.leftMargin = dp(6);
        LinearLayout.LayoutParams c3 = lp(-2, -2); c3.leftMargin = dp(6);
        h.addView(chipNet, c1);
        h.addView(chipDaemon, c2);
        h.addView(chipGuard, c3);
        chipGuard.setOnClickListener(new Click(new GuardToggle(this)));
        chipNet.setOnClickListener(new Click(new NetFix(this)));
        chipDaemon.setOnClickListener(new Click(new DaemonChipTap(this)));
        return h;
    }

    /** 守护服务（com.avalon.puller）的专属界面：说明卡片 + 状态 + 按钮 + 日志，与助手界面完全区分开 */
    private void buildPullerUi() {
        LinearLayout root = col();
        root.setBackgroundColor(C_BG);
        int pad = dp(20);
        root.setPadding(pad, dp(16), pad, pad);
        setContentView(root);

        // 头部：图标 + 标题 + 版本
        LinearLayout h = row();
        h.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        int mip = mip("ic_launcher_puller");
        if (mip != 0) logo.setImageResource(mip);
        h.addView(logo, lp(dp(46), dp(46)));
        LinearLayout t = col();
        t.setPadding(dp(10), 0, 0, 0);
        t.addView(text("Avalon 守护服务", 20, C_TEXT, true));
        t.addView(text("后台常驻组件 · v" + getVersion() + " · made by metty", 12, C_SUB));
        h.addView(t, lpw(1f, -2));
        root.addView(h);

        // 说明卡片：这个应用是干嘛的
        LinearLayout card = col();
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(rounded(C_CARD, 14));
        card.addView(text("🧩 " + getPackageName() + "   uid " + android.os.Process.myUid(), 14, C_TEXT));
        TextView tip = text("这个应用平时不用打开：装好后它在后台自动做三件事——\n① 命令桥：轮询网关手机，远程执行电脑下发的命令\n② 新装应用自动加白名单，防秒删\n③ 开机后自动静默拉起守护循环（全程不弹任何界面）\n\n日常装应用请用「Avalon 车机助手」（语音说\"打开应用商店\"）。", 13, C_SUB);
        tip.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams tp = lp(-1, -2); tp.topMargin = dp(8);
        card.addView(tip, tp);
        LinearLayout.LayoutParams cp = lp(-1, -2); cp.topMargin = dp(12);
        root.addView(card, cp);

        // 按钮行
        LinearLayout r1 = row();
        r1.setPadding(0, dp(12), 0, 0);
        r1.addView(smallButton("🔄 重启命令桥", new RestartBridge(this)), lpw(1f, -2));
        LinearLayout.LayoutParams m1 = lpw(1f, -2); m1.leftMargin = dp(8);
        r1.addView(smallButton("⬆️ 上传日志", new UploadLogs(this)), m1);
        LinearLayout.LayoutParams m2 = lpw(1f, -2); m2.leftMargin = dp(8);
        r1.addView(smallButton("🔍 存储可读性", new ProbeStorage(this)), m2);
        root.addView(r1);

        // 运行日志（复用 log() 通道）
        TextView lt = text("运行日志", 15, C_SUB, true);
        lt.setPadding(dp(4), dp(14), dp(4), dp(6));
        root.addView(lt);
        scroll = new ScrollView(this);
        log = new TextView(this);
        log.setTextSize(13);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextColor(C_TEXT);
        log.setPadding(dp(8), dp(8), dp(4), dp(4));
        scroll.addView(log);
        root.addView(scroll, lpv());
    }

    /** 状态胶囊 */
    private TextView chip() {
        TextView t = text("", 14, C_TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        return t;
    }

    private void setChip(TextView chip, int color, String s) {
        chip.setText(s);
        chip.setTextColor(color);
        GradientDrawable g = rounded(C_BG, 20);
        g.setStroke(dp(1.5f), color);
        chip.setBackground(g);
    }

    void showTab(int i) {
        for (int k = 0; k < 3; k++) {
            pages[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
            boolean on = k == i;
            tabViews[k].setBackground(rounded(on ? C_ACCENT : C_CARD, 12));
            tabViews[k].setCompoundDrawableTintList(ColorStateList.valueOf(on ? 0xFFFFFFFF : C_SUB));
        }
        if (i == 0 && !loadingApps) renderGrid();
    }

    private TextView section(String s) {
        TextView t = text(s, 15, C_SUB, true);
        t.setPadding(dp(4), dp(14), dp(4), dp(6));
        return t;
    }

    private TextView smallButton(String s, Runnable r) {
        TextView t = text(s, 14, C_TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setBackground(cardBg());
        t.setOnClickListener(new Click(r));
        return t;
    }

    // ================================================================ 页面 1：应用宫格
    private View buildAppsPage() {
        LinearLayout page = col();
        LinearLayout top = row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(0, 0, 0, dp(8));
        appCount = text("", 14, C_SUB);
        top.addView(appCount, lpw(1f, -2));
        top.addView(smallButton("🔄 刷新", new LoadApps(this, showAll)));
        LinearLayout.LayoutParams sp = lp(-2, -2); sp.leftMargin = dp(8);
        top.addView(smallButton("☰ 显示全部已安装", new ToggleAll(this)), sp);
        page.addView(top);
        ScrollView sv = new ScrollView(this);
        gridHost = col();
        sv.addView(gridHost);
        page.addView(sv, lpv());
        return page;
    }

    void loadApps(boolean all) {
        if (PULLER_PKG.equals(getPackageName())) return;   // puller 没有 gridHost
        if (loadingApps) return;
        loadingApps = true;
        gridHost.removeAllViews();
        TextView lv = text("⏳ 正在读取应用列表…", 16, C_SUB);
        lv.setGravity(Gravity.CENTER);
        lv.setPadding(0, dp(40), 0, dp(40));
        gridHost.addView(lv);
        new Thread(new LoadApps(this, all)).start();
    }

    void onAppsLoaded(ArrayList<AppItem> list, boolean all) {
        loadingApps = false;
        apps.clear();
        apps.addAll(list);
        showAll = all;
        renderGrid();
    }

    private int columns() {
        int wDp = getResources().getConfiguration().screenWidthDp;
        return Math.max(4, Math.min(10, (int) ((wDp - 40) / (150 * scale))));
    }

    void renderGrid() {
        if (gridHost == null) return;
        gridHost.removeAllViews();
        int third = 0, sys = 0, hidden = 0;
        for (AppItem a : apps) {
            if (!a.launchable) hidden++;
            else if (a.system) sys++;
            else third++;
        }
        if (showAll) appCount.setText("共 " + apps.size() + " 个应用（含 " + hidden + " 个无图标组件）");
        else appCount.setText("🚗 我装的 " + third + " 个   ·   🏢 车机自带 " + sys + " 个");
        ArrayList<AppItem> cur = new ArrayList<>();
        for (AppItem a : apps) if (a.launchable && !a.system) cur.add(a);
        if (!cur.isEmpty()) { gridHost.addView(section("🚗 我安装的（第三方应用）")); gridHost.addView(grid(cur)); }
        cur = new ArrayList<>();
        for (AppItem a : apps) if (a.launchable && a.system) cur.add(a);
        if (!cur.isEmpty()) { gridHost.addView(section("🏢 车机自带")); gridHost.addView(grid(cur)); }
        cur = new ArrayList<>();
        for (AppItem a : apps) if (!a.launchable) cur.add(a);
        if (showAll && !cur.isEmpty()) { gridHost.addView(section("🧩 没有桌面图标的组件（点开看详情）")); gridHost.addView(grid(cur)); }
        if (apps.isEmpty()) {
            TextView e = text("😱 一个应用都没读到", 16, C_SUB);
            e.setGravity(Gravity.CENTER);
            gridHost.addView(e);
        }
    }

    private View grid(ArrayList<AppItem> list) {
        LinearLayout wrap = col();
        int cols = columns();
        LinearLayout r = null;
        for (int i = 0; i < list.size(); i++) {
            if (i % cols == 0) { r = row(); wrap.addView(r); }
            LinearLayout.LayoutParams p = lpw(1f, -2);
            p.setMargins(dp(3), dp(3), dp(3), dp(3));
            r.addView(cell(list.get(i)), p);
        }
        // 最后一行补空位，保证每格等宽
        int rem = (cols - list.size() % cols) % cols;
        if (rem > 0 && r != null) for (int i = 0; i < rem; i++) r.addView(new View(this), lpw(1f, 1));
        return wrap;
    }

    private View cell(final AppItem a) {
        LinearLayout c = col();
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(4), dp(10), dp(4), dp(8));
        c.setBackground(cardBg());
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (a.icon != null) iv.setImageDrawable(a.icon);
        else { int ph = dr("ic_app_placeholder"); if (ph != 0) iv.setImageResource(ph); }
        c.addView(iv, lp(dp(78), dp(78)));
        TextView tv = text(a.label.toString(), 13, a.enabled ? C_TEXT : C_SUB);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = lp(-1, -2);
        tp.topMargin = dp(6); tp.leftMargin = dp(2); tp.rightMargin = dp(2);
        c.addView(tv, tp);
        c.setOnClickListener(new Click(new OpenApp(this, a)));
        c.setOnLongClickListener(new LongClick(new AppMenu(this, a)));
        return c;
    }

    void openApp(AppItem a) {
        if (!a.enabled) { toast("「" + a.label + "」已被停用"); return; }
        if (!a.launchable) { appDetails(a.pkg); return; }
        launchPkg(a.pkg);
    }

    void appDetails(String pkg) {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
            log("已打开应用信息: " + pkg);
        } catch (Throwable t) {
            log("打开应用信息失败: " + t);
            toast("这台车机没有应用信息页面，包名: " + pkg);
        }
    }

    /** 长按菜单：打开 / 加白名单 / 应用信息 / 卸载 */
    void showAppMenu(final AppItem a) {
        final Dialog d = new Dialog(this);
        LinearLayout box = col();
        box.setPadding(dp(18), dp(16), dp(18), dp(12));
        box.setBackground(rounded(C_CARD, 18));
        box.addView(text("🧩 " + a.label, 19, C_TEXT, true));
        TextView sub = text(a.pkg + (a.system ? "   ·   车机自带" : "   ·   第三方"), 12, C_SUB);
        LinearLayout.LayoutParams sp = lp(-1, -2); sp.bottomMargin = dp(10);
        box.addView(sub, sp);
        box.addView(menuBtn("🚀  打开", C_TEXT, new OpenApp(this, a), d));
        box.addView(menuBtn("🛡️  加入白名单", C_TEXT, new WhitelistOne(this, a), d));
        box.addView(menuBtn("ℹ️  应用信息", C_TEXT, new AppDetails(this, a), d));
        if (!a.system) box.addView(menuBtn("🗑️  卸载", C_BAD, new Uninstall(this, a), d));
        box.addView(menuBtn("✖️  关闭", C_SUB, new Dismiss(d), d));
        d.setContentView(box);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.42), LinearLayout.LayoutParams.WRAP_CONTENT);
        }
        d.show();
        menuShownAt = android.os.SystemClock.uptimeMillis();   // 长按后手指抬起那一下落在刚弹出的菜单上，不能当成点击
    }
    long menuShownAt = 0;

    private View menuBtn(String s, int color, final Runnable r, final Dialog d) {
        TextView t = text(s, 17, color, true);
        t.setPadding(dp(14), dp(13), dp(14), dp(13));
        t.setBackground(cardBg());
        LinearLayout.LayoutParams p = lp(-1, -2);
        p.topMargin = dp(6);
        t.setOnClickListener(new Click(new MenuRun(this, d, r)));
        return t;
    }

    // ================================================================ 页面 2：工具
    private View buildToolsPage() {
        LinearLayout page = col();
        ScrollView sv = new ScrollView(this);
        LinearLayout inner = col();
        sv.addView(inner);
        TextView hint = text("💡 推荐流程：确认「防秒删」是开的 → 点「沙发管家HD」装应用 → 装完回来点「刷新」。新应用会自动进白名单，不用再查包名。", 14, C_TEXT);
        hint.setLineSpacing(0, 1.25f);
        hint.setPadding(dp(14), dp(12), dp(14), dp(12));
        hint.setBackground(rounded(C_CARD, 14));
        LinearLayout.LayoutParams hp = lp(-1, -2); hp.bottomMargin = dp(12);
        inner.addView(hint, hp);
        inner.addView(section("🧰 常用"));
        inner.addView(toolRow(
                tool("防秒删", guardOn() ? "已开启 · 点击关闭" : "已关闭 · 点击开启", "ic_tool_guard", new GuardToggle(this)),
                tool("沙发管家HD", "去这里装应用", "ic_tool_store", new Launch(this, SHAFA_HD)),
                tool("修复网络", "重新关闭车机防火墙", "ic_tool_net", new NetFix(this)),
                tool("加白名单", "所有已装应用一次加完", "ic_tool_shield", new WhitelistAll(this))));
        inner.addView(toolRow(
                tool("工程模式", "uid 1000 命令控制台", "ic_tool_eng", new OpenEng(this)),
                tool("守护服务", "打开守护服务 App（命令桥·自动白名单）", "ic_tool_puller", new Launch(this, PULLER_PKG)),
                tool("刷新应用", "重新读取应用列表", "ic_tool_refresh", new LoadApps(this, showAll)),
                tool("车辆信号", "直连车机车辆数据服务实测", "ic_tool_eng", new VehicleProbeRun(this))));
        inner.addView(toolRow(
                tool("新手帮助", "三步装应用 / 没网怎么办", "ic_tool_help", new ShowHelp(this))));
        page.addView(sv, lpv());
        return page;
    }

    private LinearLayout toolRow(View... vs) {
        LinearLayout r = row();
        r.setPadding(0, 0, 0, dp(8));
        for (View v : vs) {
            LinearLayout.LayoutParams p = lpw(1f, -2);
            p.setMargins(dp(4), 0, dp(4), 0);
            r.addView(v, p);
        }
        return r;
    }

    private View tool(String title, String sub, String icon, Runnable r) {
        LinearLayout c = col();
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(6), dp(10), dp(6), dp(10));
        c.setBackground(cardBg());
        ImageView iv = new ImageView(this);
        int id = dr(icon);
        if (id != 0) iv.setImageResource(id);
        c.addView(iv, lp(dp(44), dp(44)));
        TextView t = text(title, 17, C_TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = lp(-1, -2); tp.topMargin = dp(8);
        c.addView(t, tp);
        TextView s = text(sub, 12, C_SUB);
        s.setGravity(Gravity.CENTER);
        s.setMaxLines(1);
        s.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams spp = lp(-1, -2); spp.topMargin = dp(2);
        c.addView(s, spp);
        c.setOnClickListener(new Click(r));
        return c;
    }

    // ================================================================ 页面 3：日志 / 高级
    private View buildLogPage() {
        LinearLayout page = col();
        pkgInput = new EditText(this);
        pkgInput.setSingleLine(false);
        pkgInput.setHint("手动加白名单的包名（逗号分隔）");
        pkgInput.setText(SHAFA_HD + ",com.avalon.gateway");
        pkgInput.setTextSize(14);
        pkgInput.setTextColor(C_TEXT);
        pkgInput.setHintTextColor(C_SUB);
        pathInput = new EditText(this);
        pathInput.setSingleLine(false);
        pathInput.setTextSize(14);
        pathInput.setHint("要上传的绝对路径，逗号分隔（读不了的会报错跳过）");
        pathInput.setText("/sdcard/upload");
        pathInput.setTextColor(C_TEXT);
        pathInput.setHintTextColor(C_SUB);
        LinearLayout adv = col();
        adv.setPadding(dp(12), dp(10), dp(12), dp(12));
        adv.setBackground(rounded(C_CARD, 14));
        LinearLayout.LayoutParams ap = lp(-1, -2); ap.bottomMargin = dp(8);
        page.addView(adv, ap);
        adv.addView(text("🧪 高级（一般用不到）", 15, C_SUB, true));
        adv.addView(pkgInput, lp(-1, -2));
        LinearLayout r1 = row(); r1.setPadding(0, dp(8), 0, 0);
        r1.addView(smallButton("🛡️ 加白名单（含上面输入的包名）", new WhitelistAll(this)), lpw(1f, -2));
        LinearLayout.LayoutParams l2 = lp(-2, -2); l2.leftMargin = dp(8);
        r1.addView(smallButton("▶ 启动输入的包", new LaunchInput(this)), l2);
        adv.addView(r1);
        adv.addView(pathInput, lp(-1, -2));
        LinearLayout r2 = row(); r2.setPadding(0, dp(8), 0, 0);
        String[] uploadBtns = {"⬆️ 上传选中文件", "⬆️ 上传日志", "⬆️ 上传路径", "⬆️ 专属目录", "🔍 存储可读性"};
        Runnable[] uploadRuns = {new PickUpload(this), new UploadLogs(this), new UploadPaths(this), new UploadExtDir(this), new ProbeStorage(this)};
        for (int i = 0; i < uploadBtns.length; i++) {
            LinearLayout.LayoutParams lp_ = lpw(1f, -2);
            if (i > 0) lp_.leftMargin = dp(6);
            r2.addView(smallButton(uploadBtns[i], uploadRuns[i]), lp_);
        }
        adv.addView(r2);
        scroll = new ScrollView(this);
        log = new TextView(this);
        log.setTextSize(14);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextColor(C_TEXT);
        log.setPadding(dp(8), dp(8), dp(4), dp(4));
        scroll.addView(log);
        page.addView(scroll, lpv());
        return page;
    }

    // ================================================================ 状态栏
    void refreshChips() {
        if (chipNet == null) return;
        if (netState == 1) setChip(chipNet, C_OK, "● 网络正常");
        else if (netState == 0) setChip(chipNet, C_BAD, "● 没网 · 点我修复");
        else setChip(chipNet, C_WARN, "● 网络检测中…");
        long age = daemonAge();
        if (age >= 0 && age < 40) setChip(chipDaemon, C_OK, "● 守护运行中 " + age + "s");
        else if (bridgeAge() >= 0) setChip(chipDaemon, C_WARN, "● 桥在线 · 守护未启 · 点我拉起");
        else if (age < 0) setChip(chipDaemon, C_WARN, "● 守护没开 · 点我拉起");
        else setChip(chipDaemon, C_BAD, "● 守护断线 · 点我拉起");
        setChip(chipGuard, guardOn() ? C_OK : C_BAD, guardOn() ? "● 防秒删 开" : "○ 防秒删 关");
    }

    /** 守护循环心跳距今秒数；-1 = 读不到。只看守护自己的心跳（debug.avalon.hb 属性 / /sdcard/c2d/hb 文件），
     *  绝不掺桥的心跳——桥心跳写在 bridge_hb，写混了状态就乱了。 */
    long daemonAge() {
        String v = prop("debug.avalon.hb", "");
        if (v.isEmpty()) v = readAll("/sdcard/c2d/hb").trim();
        if (v.isEmpty()) return -1;
        try { return System.currentTimeMillis() / 1000 - Long.parseLong(v.trim()); } catch (Exception e) { return -1; }
    }

    /** v2 桥心跳距今秒数（来自 puller 的 com.avalon.HB 广播）；-1 = 没收到过或太旧 */
    long bridgeAge() {
        if (bridgeHbSec <= 0) return -1;
        long a = System.currentTimeMillis() / 1000 - bridgeHbSec;
        return a < 120 ? a : -1;
    }

    void probeNet() {
        if (netProbing) return;
        netProbing = true;
        netState = -1;
        refreshChips();
        new Thread(new NetProbe(this)).start();
    }

    /** 外网探测：先小米的 generate_204，再腾讯网首页；任意一个通就算有网 */
    static int netProbe() {
        String[] urls = {"http://connect.rom.miui.com/generate_204", "http://www.qq.com/"};
        for (String u : urls) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(u).openConnection();
                c.setConnectTimeout(4000);
                c.setReadTimeout(4000);
                c.setRequestMethod("GET");
                int code = c.getResponseCode();
                if (code >= 200 && code < 400) return 1;
                Log.i(TAG, "netProbe " + u + " -> HTTP " + code);
            } catch (Throwable e) {
                Log.i(TAG, "netProbe " + u + " -> " + e);
            } finally { if (c != null) c.disconnect(); }
        }
        // HTTP 都不通时再看 TCP 能否连上（优先 IPv4）。防火墙开着时任何连接都会被丢弃；
        // 如果 TCP 通而 HTTP 不通，说明问题不在防火墙，也算"有网"，免得界面一直误报没网。
        try {
            for (String host : new String[]{"www.qq.com", "connect.rom.miui.com"}) {
                for (java.net.InetAddress addr : java.net.InetAddress.getAllByName(host)) {
                    if (!(addr instanceof java.net.Inet4Address)) continue;
                    java.net.Socket s = new java.net.Socket();
                    try {
                        s.connect(new java.net.InetSocketAddress(addr, 80), 3000);
                        return 1;
                    } catch (Throwable e) {
                        Log.i(TAG, "netProbe tcp " + addr + " -> " + e);
                    } finally { try { s.close(); } catch (Exception ignore) {} }
                }
            }
        } catch (Throwable e) {
            Log.i(TAG, "netProbe dns -> " + e);
        }
        try { Thread.sleep(300); } catch (Exception ignore) {}
        return 0;
    }

    // ================================================================ 防秒删 / 网络 / 给守护服务发指令
    boolean guardOn() { return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_GUARD, true); }

    /** 告诉车机管家"别再卸载非白名单应用"（它自己的调试开关，仅内存生效） */
    void applyGuard() {
        if (!guardOn()) return;
        try {
            sendBroadcast(new Intent(VM_DEBUG_ACTION).putExtra("debug", false));
            log("🛡️ 防秒删：已通知车机管家暂停清理非白名单应用（车机管家重启后会恢复，重新打开助手即可）");
        } catch (Throwable t) { log("防秒删广播失败: " + t); }
    }

    /** 给守护服务发指令。netfix=true：写 netfix 标记让守护循环重新关防火墙；cmd 非空：让守护服务把命令交给守护循环执行 */
    void wakePuller(boolean netfix, String cmd, String pkg) {
        try {
            String action = netfix ? ACTION_NETFIX : cmd != null ? ACTION_CMD : ACTION_WAKE;
            Intent i = new Intent(action).setPackage(PULLER_PKG).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            if (cmd != null) i.putExtra("cmd", cmd);
            if (pkg != null) i.putExtra("package", pkg);
            wakePullerSend(i);
        } catch (Throwable t) { log("通知守护服务失败: " + t); }
    }
    private void wakePullerSend(Intent i) { sendBroadcast(i); }

    void netFix() {
        if (!installed(PULLER_PKG)) {
            log("❌ 没装「守护服务」：请先在工程模式控制台运行 sh /sdcard/c2/daemon.sh，或者按帮助里的步骤安装守护服务");
            toast("🧰 先装「守护服务」才能远程修复网络");
            return;
        }
        wakePuller(true, null, null);
        log("🔧 已请求守护进程重新关闭防火墙（2 秒内生效），正在重新检测网络…");
        toast("🔧 正在修复网络…");
        ui.postDelayed(new NetProbe(this), 4000);
    }

    // ================================================================ 1. 白名单
    private void handleIntent(Intent i) {
        if (i == null) return;
        Uri data = i.getData();
        String extra = i.getStringExtra("packages");
        log("intent=" + i.getAction() + " data=" + data + " extra=" + extra);
        if (data != null && data.getQueryParameter("packages") != null) extra = data.getQueryParameter("packages");
        if (extra != null && pkgInput != null) pkgInput.setText(extra);
        addWhitelist();
    }

    private ArrayList<String> collect() {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        set.add(getPackageName());
        if (pkgInput != null) for (String s : pkgInput.getText().toString().split("[,\\s]+")) if (!s.trim().isEmpty()) set.add(s.trim());
        int third = 0;
        try {
            for (PackageInfo pi : getPackageManager().getInstalledPackages(0)) {
                if ((pi.applicationInfo.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) {
                    set.add(pi.packageName); third++;
                }
            }
        } catch (Exception e) { log("列已装包失败: " + e); }
        log("已装第三方应用 " + third + " 个");
        return new ArrayList<>(set);
    }

    void addWhitelist() {
        final ArrayList<String> list = collect();
        log("加白名单 " + list.size() + " 项: " + list);
        if (conn != null) { try { unbindService(conn); } catch (Exception ignore) {} }
        Wl.add(getApplicationContext(), list, this, null);
    }

    String getVersion() { try { PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0); return pi.versionName + "/" + pi.versionCode; } catch (Exception e) { return "?"; } }

    // ================================================================ 2. 工程模式
    void openEngMode() {
        try {
            startActivity(new Intent().setClassName(ENGMODE_PKG, ENGMODE_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            log("已拉起工程模式（uid 1000）。进菜单找「以太网检测」，那是命令控制台。");
            return;
        } catch (Exception e) { log("直拉工程模式失败: " + e); }
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(ENGMODE_PKG);
            if (i != null) { startActivity(i); return; }
        } catch (Exception e) { log("launch 失败: " + e); }
        log("工程模式拉不起来，可能未安装或被禁用");
    }

    // ================================================================ 上传
    void pickUpload() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .setType("*/*")
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_PICK_UPLOAD);
        } catch (Exception e) { log("文件选择器拉起失败: " + e); toast("这台车机没有文件选择器"); }
    }
    void uploadLogs() {
        ArrayList<String> list = new ArrayList<>();
        File f1 = Wl.logFile(this); if (f1.exists()) list.add(f1.getAbsolutePath());
        File f2 = new File(getCacheDir(), "install.apk"); if (f2.exists()) list.add(f2.getAbsolutePath());
        log("待上传 " + list.size() + " 个文件: " + list);
        Uploader.files(this, list, this);
    }
    void uploadPaths() {
        ArrayList<String> list = new ArrayList<>();
        for (String s : pathInput.getText().toString().split("[,\\s]+")) if (!s.trim().isEmpty()) list.add(s.trim());
        log("待上传 " + list.size() + " 个路径: " + list);
        Uploader.files(this, list, this);
    }
    /** App 专属外部目录（/sdcard/Android/data/<pkg>/files）：无需存储权限即可读写；控制台(uid1000)可先建目录并 cp/chmod */
    void uploadExtDir() {
        File d = getExternalFilesDir(null);
        ArrayList<String> list = new ArrayList<>();
        String info = "dir=" + d;
        if (d != null) {
            File[] fs = d.listFiles();
            info += " exists=" + d.exists() + " canRead=" + d.canRead() + " canWrite=" + d.canWrite();
            if (fs != null) for (File f : fs) if (f.isFile()) list.add(f.getAbsolutePath());
        }
        log("专属外部目录 " + info + " 文件 " + list.size() + " 个: " + list);
        if (list.isEmpty()) { log("目录为空：先在控制台 cp 文件进来并 chmod -R 755"); return; }
        Uploader.files(this, list, this);
    }
    void probeStorage() {
        File ext = android.os.Environment.getExternalStorageDirectory();
        StringBuilder sb2 = new StringBuilder("内部存储 " + ext + " canRead=" + ext.canRead());
        String[] names = null;
        try { names = ext.list(); } catch (Exception e) { sb2.append(" list异常: ").append(e); }
        if (names != null) { sb2.append(" 条目=").append(names.length).append(':'); for (int i = 0; i < names.length && i < 12; i++) sb2.append(' ').append(names[i]); }
        log(sb2.toString());
        Beacon.send("storage canRead=" + ext.canRead());
    }

    /** 启动时把"实际装着的第三方包"报给网关：包名/版本/targetSdk */
    private void reportInstalled() {
        try {
            StringBuilder sb2 = new StringBuilder("installed3p:");
            for (PackageInfo pi : getPackageManager().getInstalledPackages(0)) {
                boolean sys = (pi.applicationInfo.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                if (sys) continue;
                sb2.append(' ').append(pi.packageName).append('#').append(pi.versionCode).append("/t").append(pi.applicationInfo.targetSdkVersion);
            }
            String s = sb2.toString();
            log(s);
            for (int k = 0; k < s.length(); k += 300) Beacon.send(s.substring(k, Math.min(s.length(), k + 300)));
        } catch (Throwable e) { Beacon.send("reportInstalled ex=" + e); }
    }

    // ================================================================ 3. 安装
    void pickApk() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .setType("application/vnd.android.package-archive")
                    .addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(i, REQ_PICK_APK);
        } catch (Exception e) { log("文件选择器拉起失败: " + e); toast("这台车机没有文件选择器：请改用「沙发管家」安装，或用电脑经命令桥推送"); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK_UPLOAD) {
            ArrayList<Uri> list = new ArrayList<>();
            if (res == RESULT_OK && data != null) {
                if (data.getClipData() != null) { int n = data.getClipData().getItemCount(); for (int k = 0; k < n; k++) list.add(data.getClipData().getItemAt(k).getUri()); }
                else if (data.getData() != null) list.add(data.getData());
            }
            log("选中 " + list.size() + " 个文件: " + list);
            if (!list.isEmpty()) Uploader.uris(this, list, this);
            return;
        }
        if (req != REQ_PICK_APK) return;
        if (res != RESULT_OK || data == null || data.getData() == null) { log("未选择文件"); return; }
        Uri uri = data.getData();
        log("选中 " + uri);
        File dst = new File(getCacheDir(), "install.apk");
        try (InputStream in = new BufferedInputStream(getContentResolver().openInputStream(uri));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
            byte[] buf = new byte[1 << 16];
            int n; long total = 0;
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); total += n; }
            out.flush();
            log("已复制到 " + dst + " (" + total + " 字节)");
        } catch (Exception e) { log("复制失败: " + e); return; }
        installApk(dst);
    }

    private void installApk(File apk) {
        try {
            PackageInstaller pi = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            PackageInfo archive = getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
            if (archive != null && archive.packageName != null) {
                p.setAppPackageName(archive.packageName);
                log("APK 包名=" + archive.packageName);
                // 先把这个包名加进白名单，装完就不会被 10 秒清理带走
                ArrayList<String> one = new ArrayList<>();
                one.add(archive.packageName);
                Wl.add(getApplicationContext(), one, this, null);
            }
            sessionId = pi.createSession(p);
            log("会话 " + sessionId + " 已创建");
            try (PackageInstaller.Session s = pi.openSession(sessionId)) {
                try (OutputStream out = new BufferedOutputStream(s.openWrite("base.apk", 0, -1));
                     InputStream in = new FileInputStream(apk)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.flush();
                }
                PendingIntent pend = PendingIntent.getBroadcast(this, sessionId,
                        new Intent(SESSION_ACTION).setPackage(getPackageName()), PendingIntent.FLAG_UPDATE_CURRENT);
                s.commit(pend.getIntentSender());
                log("已提交，等待结果…");
            }
        } catch (Exception e) { log("安装失败: " + e); }
    }

    // ================================================================ 4. 直启
    void launchPkg(String pkg) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) {
                String msg = pkg + " 未安装（或没有启动入口）";
                log(msg); toast("😭 " + msg); Beacon.send("launch fail " + pkg);
                return;
            }
            startActivity(i);
            log("已启动 " + pkg); Beacon.send("launched " + pkg);
        } catch (Exception e) { log("启动失败: " + e); toast("启动失败: " + e); Beacon.send("launch ex " + pkg + " " + e); }
    }

    String firstPkg() {
        for (String s : pkgInput.getText().toString().split("[,\\s]+")) if (!s.trim().isEmpty()) return s.trim();
        return SHAFA_HD;
    }

    // ================================================================ 日志
    /** 线程安全：后台线程（上传/服务回调）调用时切回主线程再动 View */
    public void log(final String s) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) { logUi(s); return; }
        runOnUiThread(new LogRun(this, s));
    }
    void logUi(String s) {
        sb.append(s).append('\n');
        if (log != null) {
            log.setText(sb.toString());
            if (scroll != null) scroll.post(new ScrollRun(scroll));
        }
        Log.i(TAG, s);
    }
}

/* ---------- 数据 ---------- */
class AppItem {
    String pkg;
    CharSequence label = "";
    Drawable icon;
    boolean system, launchable, enabled = true;
    boolean oem;          // 装在 /data/app、但和系统应用同一张签名证书的厂商应用（按"车机自带"处理）
}

/* ---------- 顶层具名类（避免匿名类触发 d8 崩溃）---------- */
interface Sink { void log(String s); }

/** 每 3 秒刷新一次顶部状态栏 */
class StatusTick implements Runnable {
    private final MainActivity a;
    StatusTick(MainActivity a) { this.a = a; }
    @Override public void run() {
        if (!a.resumed) return;
        a.refreshChips();
        a.ui.postDelayed(this, 3000);
    }
}

class TabClick implements Runnable {
    private final MainActivity a; private final int i;
    TabClick(MainActivity a, int i) { this.a = a; this.i = i; }
    @Override public void run() { a.showTab(i); }
}

/** 后台线程读取应用列表：先取有桌面入口的，"显示全部"时再补上其余已安装包 */
class LoadApps implements Runnable {
    private final MainActivity a; private final boolean all;
    LoadApps(MainActivity a, boolean all) { this.a = a; this.all = all; }
    @Override public void run() {
        ArrayList<AppItem> out = new ArrayList<>();
        PackageManager pm = a.getPackageManager();
        try {
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(main, 0);
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            for (ResolveInfo ri : ris) {
                if (ri.activityInfo == null || ri.activityInfo.applicationInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (!seen.add(pkg)) continue;
                AppItem it = new AppItem();
                it.pkg = pkg; it.launchable = true;
                ApplicationInfo ai = ri.activityInfo.applicationInfo;
                it.system = (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                it.enabled = ai.enabled && ri.activityInfo.enabled;
                // 名称优先用应用自身的名字（application label）；入口 Activity 的 label 只作兜底
                try { it.label = ai.loadLabel(pm); } catch (Throwable t) { it.label = null; }
                if (it.label == null || it.label.length() == 0) try { it.label = ri.loadLabel(pm); } catch (Throwable t) { it.label = null; }
                if (it.label == null || it.label.length() == 0) it.label = pkg;
                try { it.icon = ri.loadIcon(pm); } catch (Throwable t) { it.icon = null; }
                out.add(it);
            }
            if (all) {
                for (PackageInfo pi : pm.getInstalledPackages(0)) {
                    if (pi.applicationInfo == null || seen.contains(pi.packageName)) continue;
                    AppItem it = new AppItem();
                    it.pkg = pi.packageName; it.launchable = false;
                    ApplicationInfo ai = pi.applicationInfo;
                    it.system = (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                    it.enabled = ai.enabled;
                    try { it.label = ai.loadLabel(pm); } catch (Throwable t) { it.label = pi.packageName; }
                    if (it.label == null || it.label.length() == 0) it.label = pi.packageName;
                    out.add(it);
                }
            }
        } catch (Throwable t) { a.log("读取应用列表失败: " + t); }
        markOemApps(pm, out);
        // 排序：第三方的在前，同类按名称；用插入排序，避免泛型 Comparator 的桥接方法
        for (int i = 1; i < out.size(); i++) {
            AppItem cur = out.get(i);
            int j = i - 1;
            while (j >= 0 && before(cur, out.get(j))) { out.set(j + 1, out.get(j)); j--; }
            out.set(j + 1, cur);
        }
        a.runOnUiThread(new AppsLoaded(a, out, all));
    }
    /**
     * 装在 /data/app、却和某个系统应用用同一张证书签名的包 = 厂商应用（例如被重签后装进模拟器的车机应用，
     * 或厂家预装到数据区、可单独升级的应用）。这类应用从标志位上看不出是自带的，这里按签名把它们归入"车机自带"。
     * 自己装的第三方应用（应用商店、本助手）用的是各自的证书，不会命中。
     */
    static void markOemApps(PackageManager pm, ArrayList<AppItem> list) {
        java.util.HashSet<String> oemCerts = new java.util.HashSet<>();
        HashMap<String, ArrayList<String>> sigs = new HashMap<>();
        int flag = android.os.Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        try {
            for (PackageInfo pi : pm.getInstalledPackages(flag)) {
                if (pi.applicationInfo == null) continue;
                ArrayList<String> keys = signerKeys(pi);
                sigs.put(pi.packageName, keys);
                if ((pi.applicationInfo.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) oemCerts.addAll(keys);
            }
        } catch (Throwable t) {
            Log.i(MainActivity.TAG, "读取签名失败，跳过厂商应用识别: " + t);
            return;
        }
        int n = 0;
        for (AppItem it : list) {
            if (it.system) continue;
            ArrayList<String> keys = sigs.get(it.pkg);
            if (keys == null) continue;
            for (String k : keys) {
                if (oemCerts.contains(k)) { it.system = true; it.oem = true; n++; break; }
            }
        }
        Log.i(MainActivity.TAG, "按签名归入车机自带的厂商应用 " + n + " 个");
    }

    /** 包的签名证书指纹列表（当前生效的证书；取不到就返回空表） */
    static ArrayList<String> signerKeys(PackageInfo pi) {
        ArrayList<String> r = new ArrayList<>();
        android.content.pm.Signature[] arr = null;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) arr = pi.signingInfo.getApkContentsSigners();
            else if (pi.signatures != null) arr = pi.signatures;
        } catch (Throwable ignore) {}
        if (arr != null) for (android.content.pm.Signature x : arr) r.add(Integer.toHexString(x.hashCode()));
        return r;
    }

    static boolean before(AppItem x, AppItem y) {
        if (x.system != y.system) return !x.system;
        if (x.launchable != y.launchable) return x.launchable;
        return x.label.toString().compareToIgnoreCase(y.label.toString()) < 0;
    }
}

class AppsLoaded implements Runnable {
    private final MainActivity a; private final ArrayList<AppItem> list; private final boolean all;
    AppsLoaded(MainActivity a, ArrayList<AppItem> list, boolean all) { this.a = a; this.list = list; this.all = all; }
    @Override public void run() { a.onAppsLoaded(list, all); }
}

class ToggleAll implements Runnable {
    private final MainActivity a;
    ToggleAll(MainActivity a) { this.a = a; }
    @Override public void run() { a.loadApps(!a.showAll); }
}

class OpenApp implements Runnable {
    private final MainActivity a; private final AppItem item;
    OpenApp(MainActivity a, AppItem item) { this.a = a; this.item = item; }
    @Override public void run() { a.openApp(item); }
}

class AppMenu implements Runnable {
    private final MainActivity a; private final AppItem item;
    AppMenu(MainActivity a, AppItem item) { this.a = a; this.item = item; }
    @Override public void run() { a.showAppMenu(item); }
}

/** 给单个包加白名单（长按菜单） */
class WhitelistOne implements Runnable {
    private final MainActivity a; private final AppItem item;
    WhitelistOne(MainActivity a, AppItem item) { this.a = a; this.item = item; }
    @Override public void run() {
        if (item.system) { a.toast("🚗 车机自带的应用不需要加白名单"); return; }
        ArrayList<String> one = new ArrayList<>();
        one.add(item.pkg);
        Wl.add(a.getApplicationContext(), one, a, null);
        a.toast("🛡️ 已把 " + item.label + " 加入白名单");
    }
}

class AppDetails implements Runnable {
    private final MainActivity a; private final AppItem item;
    AppDetails(MainActivity a, AppItem item) { this.a = a; this.item = item; }
    @Override public void run() { a.appDetails(item.pkg); }
}

class Uninstall implements Runnable {
    private final MainActivity a; private final AppItem item;
    Uninstall(MainActivity a, AppItem item) { this.a = a; this.item = item; }
    @Override public void run() {
        // 先走系统的卸载确认界面（需要 REQUEST_DELETE_PACKAGES）；车机没有这个界面时改走命令桥
        try {
            PackageInstaller pi = a.getPackageManager().getPackageInstaller();
            Intent intent = new Intent(a, MainActivity.class).setAction("com.avalon.helper.UNINSTALL").setData(Uri.parse("package:" + item.pkg));
            PendingIntent p = PendingIntent.getActivity(a, item.pkg.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT);
            pi.uninstall(item.pkg, p.getIntentSender());
            a.log("🗑️ 已请求卸载 " + item.pkg + "（车机若弹出确认框，请点确定）");
            return;
        } catch (Throwable t) { a.log("系统卸载入口不可用: " + t); }
        if (a.installed(MainActivity.PULLER_PKG)) {
            a.wakePuller(false, "cmd package uninstall " + item.pkg, item.pkg);
            a.log("🗑️ 已交给守护进程卸载 " + item.pkg + "（2 秒内执行）");
        } else a.toast("😅 无法卸载：车机没有卸载确认界面，也没装「守护服务」");
    }
}

class Dismiss implements Runnable {
    private final Dialog d;
    Dismiss(Dialog d) { this.d = d; }
    @Override public void run() { try { d.dismiss(); } catch (Exception ignore) {} }
}

/** 菜单项：菜单刚弹出的 450ms 内忽略点击（长按后抬手那一下会落在菜单上） */
class MenuRun implements Runnable {
    private final MainActivity a; private final Dialog d; private final Runnable r;
    MenuRun(MainActivity a, Dialog d, Runnable r) { this.a = a; this.d = d; this.r = r; }
    @Override public void run() {
        if (android.os.SystemClock.uptimeMillis() - a.menuShownAt < 450) return;
        try { d.dismiss(); } catch (Exception ignore) {}
        r.run();
    }
}

/** 防秒删开关 */
class GuardToggle implements Runnable {
    private final MainActivity a;
    GuardToggle(MainActivity a) { this.a = a; }
    @Override public void run() {
        boolean on = !a.guardOn();
        a.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE).edit().putBoolean(MainActivity.KEY_GUARD, on).apply();
        if (on) a.applyGuard();
        else a.log("已关闭「防秒删」：车机管家会按原逻辑清理不在白名单的应用（下次打开助手不再自动开启）");
        a.refreshChips();
        a.toast(on ? "🛡️ 防秒删已开启：新装的应用不会再被秒删" : "⚠️ 防秒删已关闭");
    }
}

class Launch implements Runnable {
    private final MainActivity a; private final String pkg;
    Launch(MainActivity a, String pkg) { this.a = a; this.pkg = pkg; }
    @Override public void run() {
        if (MainActivity.PULLER_PKG.equals(pkg) && !MainActivity.PULLER_PKG.equals(a.getPackageName())) {
            // 顺便让守护服务把常驻服务拉起来（新装应用自动白名单）
            a.wakePuller(false, null, null);
        }
        a.launchPkg(pkg);
    }
}

class LaunchInput implements Runnable {
    private final MainActivity a;
    LaunchInput(MainActivity a) { this.a = a; }
    @Override public void run() { a.launchPkg(a.firstPkg()); }
}

/** 顶部「守护」状态胶囊的点击：拉起守护服务的命令桥并报告状态（v25 之前这里错误地弹了新手帮助） */
class DaemonChipTap implements Runnable {
    private final MainActivity a;
    DaemonChipTap(MainActivity a) { this.a = a; }
    @Override public void run() {
        if (!a.installed(MainActivity.PULLER_PKG)) { a.toast("未安装守护服务（com.avalon.puller）"); return; }
        a.wakePuller(false, null, null);
        long age = a.daemonAge();
        if (age >= 0 && age < 40) { a.toast("🟢 守护运行中（心跳 " + age + "s），命令桥已保持活跃"); a.log("点击守护状态：运行中，已发 WAKE"); }
        else { a.toast("🟡 已静默拉起守护循环（10 秒内心跳变绿，不弹页面）"); a.log("点击守护状态：未运行/未知，静默拉起"); }
    }
}

/** 守护服务界面上的「重启命令桥」按钮：重写守护脚本并重新 startService */
class RestartBridge implements Runnable {
    private final MainActivity a;
    RestartBridge(MainActivity a) { this.a = a; }
    @Override public void run() {
        try { BridgeService.prepare(); a.log("已重写 /sdcard/c2/daemon.sh v" + BridgeService.DAEMON_VER); } catch (Throwable e) { a.log("prepare 失败: " + e); }
        a.startBridge();
        a.toast("命令桥已重启");
    }
}

/** 修复网络：守护进程重新关闭防火墙，然后重新探测 */
class NetFix implements Runnable {
    private final MainActivity a;
    NetFix(MainActivity a) { this.a = a; }
    @Override public void run() { a.netFix(); }
}

class NetProbe implements Runnable {
    private final MainActivity a;
    private final long delayMs;
    NetProbe(MainActivity a) { this(a, 0); }
    /** delayMs > 0：先等一会儿再探测（用于周期性重探）。必须放在后台线程里跑：主线程不允许联网 */
    NetProbe(MainActivity a, long delayMs) { this.a = a; this.delayMs = delayMs; }
    @Override public void run() {
        if (delayMs > 0) try { Thread.sleep(delayMs); } catch (Exception ignore) { return; }
        int r = MainActivity.netProbe();
        if (r == 1) { a.netFail = 0; a.netState = 1; }
        else { a.netFail++; if (a.netFail >= 2) a.netState = 0; else if (a.netFail == 1) a.netState = -1; }
        a.netProbing = false;
        a.runOnUiThread(new NetResult(a, r));
    }
}

class NetResult implements Runnable {
    private final MainActivity a; private final int r;
    NetResult(MainActivity a, int r) { this.a = a; this.r = r; }
    @Override public void run() {
        if (a.resumed) {
            a.refreshChips();
            if (r == 1) a.log("🌐 网络正常");
            else a.log("📵 网络不通（防火墙没关，或者车机没连上网）");
            // 15 秒后在后台线程重探。以前这里用主线程的 Handler 延后执行，导致之后每次探测都因
            // "主线程不允许联网" 而失败，界面会从第二次起一直显示没网
            new Thread(new NetProbe(a, 15000)).start();
        }
    }
}

class WhitelistAll implements Runnable {
    private final MainActivity a;
    WhitelistAll(MainActivity a) { this.a = a; }
    @Override public void run() { a.addWhitelist(); a.toast("🛡️ 正在把所有已装应用写入白名单…"); }
}

class OpenEng implements Runnable {
    private final MainActivity a;
    OpenEng(MainActivity a) { this.a = a; }
    @Override public void run() { a.openEngMode(); }
}

class PickApk implements Runnable {
    private final MainActivity a;
    PickApk(MainActivity a) { this.a = a; }
    @Override public void run() { a.pickApk(); }
}

class PickUpload implements Runnable {
    private final MainActivity a;
    PickUpload(MainActivity a) { this.a = a; }
    @Override public void run() { a.pickUpload(); }
}

class UploadLogs implements Runnable {
    private final MainActivity a;
    UploadLogs(MainActivity a) { this.a = a; }
    @Override public void run() { a.uploadLogs(); }
}

class UploadPaths implements Runnable {
    private final MainActivity a;
    UploadPaths(MainActivity a) { this.a = a; }
    @Override public void run() { a.uploadPaths(); }
}

class UploadExtDir implements Runnable {
    private final MainActivity a;
    UploadExtDir(MainActivity a) { this.a = a; }
    @Override public void run() { a.uploadExtDir(); }
}

class ProbeStorage implements Runnable {
    private final MainActivity a;
    ProbeStorage(MainActivity a) { this.a = a; }
    @Override public void run() { a.probeStorage(); }
}

/** 新手帮助 / 守护进程说明 */
class ShowHelp implements Runnable {
    private final MainActivity a;
    ShowHelp(MainActivity a) { this.a = a; }
    static final String HELP =
            "🧑‍🔧 三步装应用\n" +
            "1️⃣ 用语音说「打开应用商店」打开本助手，确认右上角「防秒删」是开的\n" +
            "2️⃣ 点「沙发管家HD」→ 下载并安装你想要的应用\n" +
            "3️⃣ 装完回到这里点「刷新」。新应用会自动进白名单，不用再去查包名\n\n" +
            "📶 装好的应用没网？\n" +
            "冷启动后车机的 OEM 防火墙默认是开着的，所有第三方应用都会「没网」。守护进程负责关它：\n" +
            "· 顶部「守护运行中」→ 点「修复网络」，2 秒内生效\n" +
            "· 顶部「守护未运行」→ 守护服务开机后会静默自动拉起（不弹任何页面）；防火墙自愈需要 uid1000，等不到时手动：助手「工具」→「工程模式」→「以太网检测」→ 输入 sh /sdcard/c2/daemon.sh → 运行\n\n" +
            "🛡️ 防秒删是什么？\n" +
            "车机管家每 10 秒会把「不在白名单的第三方应用」静默卸载。防秒删是车机管家自带的调试开关，打开后它不再卸载；每次打开助手都会自动打开一次。\n\n" +
            "⚠️ 注意\n" +
            "· 不要在驾驶时操作\n" +
            "· 工程模式里有烧机、刷底层固件、EOL、恢复出厂等危险项，不要碰\n" +
            "· 防秒删在车机管家进程重启后会失效，重新打开助手即可\n\n" +
            "✍️ made by metty";
    @Override public void run() {
        final Dialog d = new Dialog(a);
        ScrollView sv = new ScrollView(a);
        LinearLayout box = a.col();
        box.setPadding(a.dp(20), a.dp(18), a.dp(20), a.dp(14));
        box.setBackground(a.rounded(MainActivity.C_CARD, 18));
        TextView t = a.text(HELP, 15, MainActivity.C_TEXT);
        t.setLineSpacing(0, 1.2f);
        box.addView(t);
        TextView close = a.text("👌 知道了", 17, MainActivity.C_TEXT, true);
        close.setGravity(android.view.Gravity.CENTER);
        close.setPadding(a.dp(14), a.dp(13), a.dp(14), a.dp(13));
        close.setBackground(a.cardBg());
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2); cp.topMargin = a.dp(14);
        close.setOnClickListener(new Click(new Dismiss(d)));
        box.addView(close, cp);
        sv.addView(box);
        d.setContentView(sv);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout((int) (a.getResources().getDisplayMetrics().widthPixels * 0.5), LinearLayout.LayoutParams.WRAP_CONTENT);
        }
        d.show();
    }
}

/** 应用增删监听：新装第三方应用 → 立刻加白名单（车机管家的 10 秒清理跑不过它）；列表变化 → 刷新宫格 */
class PkgWatch extends BroadcastReceiver {
    private final MainActivity a;
    PkgWatch(MainActivity a) { this.a = a; }
    static IntentFilter filter() {
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addDataScheme("package");
        return f;
    }
    @Override public void onReceive(Context ctx, Intent i) {
        if (i == null) return;
        Uri u = i.getData();
        String pkg = u == null ? null : u.getSchemeSpecificPart();
        String act = i.getAction();
        boolean added = Intent.ACTION_PACKAGE_ADDED.equals(act) && !i.getBooleanExtra(Intent.EXTRA_REPLACING, false);
        a.log("📦 " + act.substring(act.lastIndexOf('.') + 1) + " " + pkg);
        if (added && pkg != null && !ctx.getPackageName().equals(pkg)) {
            new Thread(new AutoWl(ctx.getApplicationContext(), pkg)).start();
            a.applyGuard();
        }
        a.runOnUiThread(new PkgChanged(a));
    }
}

class PkgChanged implements Runnable {
    private final MainActivity a;
    PkgChanged(MainActivity a) { this.a = a; }
    @Override public void run() { a.loadApps(a.showAll); }
}

class LongClick implements View.OnLongClickListener {
    private final Runnable r;
    LongClick(Runnable r) { this.r = r; }
    @Override public boolean onLongClick(View v) { r.run(); return true; }
}

/** 白名单调用（Activity 与 Receiver 共用）：bind WhiteAppsService → transact(1) → 回调 */
class Wl {
    static void add(Context ctx, ArrayList<String> list, Sink sink, Runnable done) {
        sink.log("加白名单 " + list.size() + " 项: " + list);
        WlConn c = new WlConn(ctx.getApplicationContext(), list, sink, done);
        boolean bound = false;
        try { bound = ctx.bindService(new Intent(MainActivity.VM_ACTION).setPackage(MainActivity.VM_PKG), c, Context.BIND_AUTO_CREATE); } catch (Exception e) { sink.log("bind(带包名) 异常: " + e); }
        if (!bound) { try { bound = ctx.bindService(new Intent(MainActivity.VM_ACTION), c, Context.BIND_AUTO_CREATE); sink.log("bind(隐式)=" + bound); } catch (Exception e) { sink.log("bind(隐式) 异常: " + e); } }
        else sink.log("bind=" + bound);
        if (!bound) Beacon.send("bind failed");
        if (!bound && done != null) done.run();
    }

    /** 自己 + 默认包 + 已装第三方 */
    static ArrayList<String> collect(Context ctx, ArrayList<String> extra) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        set.add(ctx.getPackageName());
        if (extra != null) for (String s : extra) if (s != null && !s.trim().isEmpty()) set.add(s.trim());
        try {
            for (PackageInfo pi : ctx.getPackageManager().getInstalledPackages(0)) {
                if ((pi.applicationInfo.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) set.add(pi.packageName);
            }
        } catch (Exception ignore) {}
        return new ArrayList<>(set);
    }

    static File logFile(Context ctx) { return new File(ctx.getFilesDir(), "trigger.log"); }
    static void appendLog(Context ctx, String line) {
        Log.i(MainActivity.TAG, line);
        try (FileWriter w = new FileWriter(logFile(ctx), true)) { w.write(line + "\n"); } catch (Exception ignore) {}
    }
}

class WlConn implements ServiceConnection {
    private final Context ctx; private final ArrayList<String> list; private final Sink sink; private final Runnable done;
    WlConn(Context ctx, ArrayList<String> list, Sink sink, Runnable done) { this.ctx = ctx; this.list = list; this.sink = sink; this.done = done; }
    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        sink.log("已连上 " + name);
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        data.writeInterfaceToken(MainActivity.VM_DESC);
        data.writeStringList(list);
        int r = -1;
        try {
            boolean ok = binder.transact(1, data, reply, 0);
            reply.readException();
            r = reply.readInt();
            sink.log("addWhiteApp transact=" + ok + " 返回=" + r + (r == 1 ? "  ✔ 成功" : "  ✘ 失败"));
            Beacon.send("addWhiteApp ret=" + r + " list=" + list.size());
        } catch (Exception e) {
            sink.log("addWhiteApp 异常: " + e);
            Beacon.send("addWhiteApp ex=" + e);
        } finally {
            data.recycle(); reply.recycle();
            try { ctx.unbindService(this); } catch (Exception ignore) {}
            if (done != null) try { done.run(); } catch (Exception e) { sink.log("done 异常: " + e); }
        }
    }
    @Override public void onServiceDisconnected(ComponentName name) { sink.log("断开 " + name); }
}

class StartUi implements Runnable {
    private final Context ctx; private final PendingResult pr;
    StartUi(Context ctx, PendingResult pr) { this.ctx = ctx; this.pr = pr; }
    @Override public void run() {
        try {
            ctx.startActivity(new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            Wl.appendLog(ctx, "TRIGGER 已拉起界面");
        } catch (Exception e) {
            Wl.appendLog(ctx, "TRIGGER 拉起界面失败(后台限制?) " + e);
        }
        if (pr != null) try { pr.finish(); } catch (Exception ignore) {}
    }
}

class FileSink implements Sink {
    private final Context ctx;
    FileSink(Context ctx) { this.ctx = ctx; }
    @Override public void log(String s) { Wl.appendLog(ctx, s); }
}

class SessionReceiver extends BroadcastReceiver {
    private final MainActivity a;
    SessionReceiver(MainActivity a) { this.a = a; }
    @Override public void onReceive(Context ctx, Intent intent) { a.onSessionStatus(intent); }
}

/** 守护服务(puller) 每 10 秒广播一次桥心跳（com.avalon.HB）；分区存储下助手读不到 /sdcard/c2d/hb，改走应用间广播 */
class HbReceiver extends BroadcastReceiver {
    private final MainActivity a;
    HbReceiver(MainActivity a) { this.a = a; }
    @Override public void onReceive(Context ctx, Intent intent) {
        try {
            long t = intent.getLongExtra("t", 0);
            if (t > 0) { a.bridgeHbSec = t; a.refreshChips(); }
        } catch (Throwable ignore) {}
    }
}

class Click implements View.OnClickListener {
    private final Runnable r;
    Click(Runnable r) { this.r = r; }
    @Override public void onClick(View v) { r.run(); }
}

class ScrollRun implements Runnable {
    private final ScrollView sv;
    ScrollRun(ScrollView sv) { this.sv = sv; }
    @Override public void run() { sv.fullScroll(ScrollView.FOCUS_DOWN); }
}

class LogRun implements Runnable {
    private final MainActivity a;
    private final String s;
    LogRun(MainActivity a, String s) { this.a = a; this.s = s; }
    @Override public void run() { a.logUi(s); }
}

/** 车辆信号探针：以本应用包名（白名单内）绑定 SVCarInfo 的 CarInfoService，直读车速与空调信号 */
class VehicleProbeRun implements Runnable, ServiceConnection {
    private static final String DESCRIPTOR = "com.desay_svautomotive.libsvcarinfo.ICarInfo";
    private static final int T_GET_ITEM_VALUES = 3;      // getItemValues(int id, int n) → int[]
    private static final int T_GET_SPEED = 9;            // getSpeed() → float
    private static final int T_GET_READ_CONFIG = 31;     // getReadConfigPropList(int) → int[]
    private static final int T_GET_WRITE_CONFIG = 32;    // getWriteConfigPropList(int) → int[]
    private static final int ID_TEMP_DRIVER = 557843002; // SVCAR_READ_AIRCONDITIONFRONT_TEMPERATUREDRIVER
    private static final int ID_TEMP_FDR = 557885822;    // SVCAR_READ_AIRCONDITIONFRONT_FDRTEMPERATURESETTING
    private final MainActivity a;
    private IBinder remote;
    private boolean bound;
    VehicleProbeRun(MainActivity a) { this.a = a; }
    @Override public void run() {
        a.log("🚗 车辆信号探针：绑定车机车辆数据服务（SVCarInfo.CarInfoService）…");
        Intent i = new Intent();
        i.setComponent(new ComponentName("com.desay_svautomotive.svcarinfo",
                "com.desay_svautomotive.svcarinfo.CarInfoService"));
        try {
            bound = a.bindService(i, this, Context.BIND_AUTO_CREATE);
            if (bound) a.log("⏳ bindService 返回 true，等待服务连接回调（真车约需 1~5 秒）…");
            else a.log("❌ bindService 返回 false：服务不存在或被禁用");
        } catch (Throwable e) {
            a.log("❌ bindService 异常（权限或组件问题）: " + e);
        }
    }
    @Override public void onServiceConnected(ComponentName n, IBinder binder) {
        remote = binder;
        try {
            a.log("✅ 绑定成功！binder 接口=" + binder.getInterfaceDescriptor());
            a.log("🚗 车速 getSpeed()=" + speed());
            int[] rd = intList(T_GET_READ_CONFIG, 0);
            if (rd != null) {
                a.log("📖 可读信号 " + rd.length + " 个"
                        + (contains(rd, ID_TEMP_DRIVER) ? "，含主驾空调温度 557843002" : "（不含空调温度，看下面的直读结果）"));
            } else {
                a.log("📖 可读信号列表 = null");
            }
            int[] wr = intList(T_GET_WRITE_CONFIG, 0);
            a.log("✍️ 可写信号 " + (wr == null ? "= null" : wr.length + " 个"));
            a.log("🌡️ 主驾空调温度 getItemValues(" + ID_TEMP_DRIVER + ")=" + fmt(item(ID_TEMP_DRIVER)));
            a.log("🌡️ 温度设定值 getItemValues(" + ID_TEMP_FDR + ")=" + fmt(item(ID_TEMP_FDR)));
            a.log("🏁 探针完成：网关已通，读写空调只差把这些信号接进界面");
        } catch (Throwable e) {
            a.log("❌ 调用异常: " + e);
        }
        try { if (bound) a.unbindService(this); } catch (Throwable ignore) {}
        bound = false;
    }
    @Override public void onServiceDisconnected(ComponentName n) { bound = false; }
    private float speed() throws RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            remote.transact(T_GET_SPEED, d, r, 0);
            r.readException();
            return r.readFloat();
        } finally { r.recycle(); d.recycle(); }
    }
    private int[] intList(int code, int arg) throws RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            d.writeInt(arg);
            remote.transact(code, d, r, 0);
            r.readException();
            return r.createIntArray();
        } finally { r.recycle(); d.recycle(); }
    }
    private int[] item(int id) throws RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(DESCRIPTOR);
            d.writeInt(id);
            d.writeInt(1);
            remote.transact(T_GET_ITEM_VALUES, d, r, 0);
            r.readException();
            return r.createIntArray();
        } finally { r.recycle(); d.recycle(); }
    }
    private static boolean contains(int[] x, int v) {
        if (x == null) return false;
        for (int i : x) if (i == v) return true;
        return false;
    }
    private static String fmt(int[] x) {
        if (x == null) return "null";
        StringBuilder sb = new StringBuilder("[");
        for (int v : x) sb.append(v).append(' ');
        return sb.append("]").toString();
    }
}
