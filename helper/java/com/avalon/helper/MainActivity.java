package com.avalon.helper;

import android.app.Activity;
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
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.util.Log;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;

/**
 * 白名单助手：车机（德赛 23MM 平台）第三方应用。
 *  1) 启动即把 自己 + 输入框包名 + 所有已装第三方应用 写进车机管家白名单（WhiteAppsService.addWhiteApp，事务 1）
 *  2) 打开工程模式（com.desaysv.dsvengmode，uid 1000，带命令控制台）
 *  3) 走系统文件选择器从 U 盘选 APK → PackageInstaller 会话安装
 *  4) 直启任意包（桌面没图标时用）
 */
public class MainActivity extends Activity implements Sink {
    static final String TAG = "AvalonHelper";
    static final String VM_PKG = "com.desaysv.vehiclemonitor";
    static final String VM_ACTION = "vehiclemonitor.aidl.WHITE_APPS_SERVICE";
    static final String VM_DESC = "com.desaysv.vehiclemonitor.aidl.WhiteAppsRemote";
    static final String SHAFA = "com.shafa.market";
    private static final String ENGMODE_PKG = "com.desaysv.dsvengmode";
    private static final String ENGMODE_MAIN = "com.desaysv.dsvengmode.activity.MainActivity";
    private static final String SESSION_ACTION = "com.avalon.helper.SESSION_STATUS";
    private static final int REQ_PICK_APK = 1;
    private static final int REQ_PICK_UPLOAD = 2;

    private TextView log;
    private EditText pkgInput;
    private EditText pathInput;
    private ScrollView scroll;
    private final StringBuilder sb = new StringBuilder();
    private ServiceConnection conn;
    private int sessionId = -1;

    private final SessionReceiver sessionReceiver = new SessionReceiver(this);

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
        buildUi();
        registerReceiver(sessionReceiver, new IntentFilter(SESSION_ACTION));
        log("uid=" + android.os.Process.myUid() + " pkg=" + getPackageName() + " v" + getVersion());
        Beacon.send("activity v" + getVersion() + " intent=" + getIntent().getAction() + " data=" + getIntent().getData());
        reportInstalled();
        File tl = Wl.logFile(this);
        if (tl.exists()) { try { java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(tl)); String l; while ((l = r.readLine()) != null) log("  " + l); r.close(); } catch (Exception ignore) {} }
        handleIntent(getIntent());
        // AUTO_PULL: 作为"取文件"小包（com.avalon.puller, targetSdk 22 自带存储权限）启动后自动上传内部存储里的文件
        if ("com.avalon.puller".equals(getPackageName())) {
            probeStorage();
            // 取文件小包 v2：递归上传 /sdcard/fota_dump（控制台 cp + chmod 进来的），外加 /sdcard/upload
            ArrayList<String[]> pairs = Uploader.collectTree("/sdcard/fota_dump");
            for (String p : new String[]{"/sdcard/upload"}) if (new File(p).isFile()) pairs.add(new String[]{p, null});
            log("取文件小包 v2：待上传 " + pairs.size() + " 个文件");
            long total = 0; for (String[] pr : pairs) total += new File(pr[0]).length();
            log("总大小 " + total + " 字节");
            Beacon.send("puller v2 files=" + pairs.size() + " bytes=" + total);
            Uploader.pairs(this, pairs, this);
            // 取文件小包 v4：写入 uid 1000 守护脚本 + 启动命令桥；每一步都上报，出错不崩
            try { BridgeService.prepare(); Beacon.send("puller v4 daemon.sh written"); log("已写入 /sdcard/c2/daemon.sh"); }
            catch (Throwable e) { Beacon.send("prepare ex=" + e); log("写 daemon.sh 失败: " + e); }
            try { startService(new Intent(this, BridgeService.class)); Beacon.send("bridge service startService ok"); log("已启动命令桥服务"); }
            catch (Throwable e) { Beacon.send("startService ex=" + e); log("启动命令桥失败: " + e); }
            try { java.util.List<android.content.pm.PackageInfo> pl = getPackageManager().getInstalledPackages(0); StringBuilder sb2 = new StringBuilder("installed3p:"); for (android.content.pm.PackageInfo pi : pl) if ((pi.applicationInfo.flags & 9) == 0) sb2.append(' ').append(pi.packageName); Beacon.send(sb2.toString()); log(sb2.toString()); }
            catch (Throwable e) { Beacon.send("startService ex=" + e); log("启动命令桥失败: " + e); }
        }
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handleIntent(i); }

    @Override protected void onDestroy() {
        if (conn != null) { try { unbindService(conn); } catch (Exception ignore) {} conn = null; }
        try { unregisterReceiver(sessionReceiver); } catch (Exception ignore) {}
        super.onDestroy();
    }

    // ---------------- UI ----------------
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("白名单助手（23MM）");
        title.setTextSize(26);
        root.addView(title);

        pkgInput = new EditText(this);
        pkgInput.setSingleLine(false);
        pkgInput.setHint("要加白名单的包名，逗号分隔");
        pkgInput.setText(SHAFA + ",com.avalon.gateway");
        pkgInput.setTextSize(16);
        root.addView(pkgInput, new LinearLayout.LayoutParams(-1, -2));

        pathInput = new EditText(this);
        pathInput.setSingleLine(false);
        pathInput.setTextSize(14);
        pathInput.setHint("要上传的绝对路径，逗号分隔（读不了的会报错跳过）");
        pathInput.setSingleLine(false);
        pathInput.setText("/sdcard/upload");
        root.addView(pathInput, new LinearLayout.LayoutParams(-1, -2));
        // 快捷启动行：不用再输包名
        LinearLayout quick = row();
        root.addView(quick);
        btn(quick, "启动取文件小包", new Act(this, 20));
        btn(quick, "启动沙发管家HD", new Act(this, 21));
        btn(quick, "启动甲壳虫", new Act(this, 22));
        btn(quick, "启动电视版沙发管家", new Act(this, 23));
        LinearLayout row1 = row(), row2 = row(), row3 = row();
        root.addView(row1); root.addView(row2); root.addView(row3);
        btn(row1, "① 加白名单", new Act(this, 1));
        btn(row1, "② 打开工程模式", new Act(this, 2));
        btn(row2, "③ 选 APK 安装（U盘）", new Act(this, 3));
        btn(row2, "④ 启动输入包", new Act(this, 4));
        btn(row2, "启动沙发管家", new Act(this, 5));
        btn(row3, "⑤ 上传文件（可多选）", new Act(this, 6));
        btn(row3, "⑥ 上传本应用日志", new Act(this, 7));
        btn(row3, "⑦ 上传上面的路径", new Act(this, 8));
        LinearLayout row4 = row();
        root.addView(row4);
        btn(row4, "⑧ 上传专属目录(Android/data)", new Act(this, 9));
        btn(row4, "⑨ 查看内部存储可读性", new Act(this, 10));
        scroll = new ScrollView(this);
        log = new TextView(this);
        log.setTextSize(15);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setPadding(8, 8, 8, 8);
        scroll.addView(log);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    private void btn(LinearLayout row, String text, Runnable r) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setOnClickListener(new Click(r));
        row.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    /** 线程安全：后台线程（上传/服务回调）调用时切回主线程再动 View */
    public void log(final String s) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) { logUi(s); return; }
        runOnUiThread(new LogRun(this, s));
    }
    void logUi(String s) {
        sb.append(s).append('\n');
        if (log != null) { log.setText(sb.toString()); scroll.post(new ScrollRun(scroll)); }
        android.util.Log.i(TAG, s);
    }

    private String firstPkg() {
        for (String s : pkgInput.getText().toString().split("[,\\s]+")) if (!s.trim().isEmpty()) return s.trim();
        return SHAFA;
    }

    // ---------------- 1. 白名单 ----------------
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

    private void addWhitelist() {
        final ArrayList<String> list = collect();
        log("加白名单 " + list.size() + " 项: " + list);
        if (conn != null) { try { unbindService(conn); } catch (Exception ignore) {} }
        Wl.add(getApplicationContext(), list, this, null);
    }

    void doAction(int code) {
        switch (code) {
            case 1: addWhitelist(); break;
            case 2: openEngMode(); break;
            case 3: pickApk(); break;
            case 4: launchPkg(firstPkg()); break;
            case 5: launchPkg(SHAFA); break;
            case 6: pickUpload(); break;
            case 7: uploadLogs(); break;
            case 8: uploadPaths(); break;
            case 9: uploadExtDir(); break;
            case 10: probeStorage(); break;
            case 20: launchPkg("com.avalon.puller"); break;
            case 21: launchPkg("com.shafa.markethd"); break;
            case 22: launchPkg("com.nenya.jiakechong"); break;
            case 23: launchPkg("com.shafa.market"); break;
            default: break;
        }
    }

    private String getVersion() { try { PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0); return pi.versionName + "/" + pi.versionCode; } catch (Exception e) { return "?"; } }

    // ---------------- 2. 工程模式 ----------------

    private void openEngMode() {
        try {
            startActivity(new Intent().setClassName(ENGMODE_PKG, ENGMODE_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            log("已拉起工程模式 MainActivity（uid 1000）。进菜单找带输入框的命令页（以太网检测/executeShell）。");
            return;
        } catch (Exception e) { log("直拉工程模式失败: " + e); }
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(ENGMODE_PKG);
            log("getLaunchIntentForPackage=" + i);
            if (i != null) { startActivity(i); return; }
        } catch (Exception e) { log("launch 失败: " + e); }
        log("工程模式拉不起来，可能未安装或被禁用");
    }

    // ---------------- 上传 ----------------
    private void pickUpload() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .setType("*/*")
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_PICK_UPLOAD);
        } catch (Exception e) { log("文件选择器拉起失败: " + e); }
    }
    private void uploadLogs() {
        ArrayList<String> list = new ArrayList<>();
        File f1 = Wl.logFile(this); if (f1.exists()) list.add(f1.getAbsolutePath());
        File f2 = new File(getCacheDir(), "install.apk"); if (f2.exists()) list.add(f2.getAbsolutePath());
        log("待上传 " + list.size() + " 个文件: " + list);
        Uploader.files(this, list, this);
    }
    private void uploadPaths() {
        ArrayList<String> list = new ArrayList<>();
        for (String s : pathInput.getText().toString().split("[,\\s]+")) if (!s.trim().isEmpty()) list.add(s.trim());
        log("待上传 " + list.size() + " 个路径: " + list);
        Uploader.files(this, list, this);
    }
    /** App 专属外部目录（/sdcard/Android/data/<pkg>/files）：无需存储权限即可读写；控制台(uid1000)可先建目录并 cp/chmod */
    private void uploadExtDir() {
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
    private void probeStorage() {
        File ext = android.os.Environment.getExternalStorageDirectory();
        StringBuilder sb2 = new StringBuilder("内部存储 " + ext + " canRead=" + ext.canRead());
        String[] names = null;
        try { names = ext.list(); } catch (Exception e) { sb2.append(" list异常: ").append(e); }
        if (names != null) { sb2.append(" 条目=").append(names.length).append(':'); for (int i = 0; i < names.length && i < 12; i++) sb2.append(' ').append(names[i]); }
        log(sb2.toString());
        Beacon.send("storage canRead=" + ext.canRead());
    }
    public static String hex(byte[] b) { StringBuilder sb = new StringBuilder(); for (byte x : b) sb.append(String.format("%02x", x & 0xff)); return sb.toString(); }
    public static byte[] hexToBytes(String h) { int n = h.length() / 2; byte[] b = new byte[n]; for (int i = 0; i < n; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16); return b; }
    /** 启动时把"实际装着的第三方包"报给网关：包名/版本/targetSdk/安装来源 */
    private void reportInstalled() {
        try {
            StringBuilder sb2 = new StringBuilder("installed3p:");
            for (android.content.pm.PackageInfo pi : getPackageManager().getInstalledPackages(0)) {
                boolean sys = (pi.applicationInfo.flags & (android.content.pm.ApplicationInfo.FLAG_SYSTEM | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                if (sys) continue;
                sb2.append(' ').append(pi.packageName).append('#').append(pi.versionCode).append("/t").append(pi.applicationInfo.targetSdkVersion);
            }
            String s = sb2.toString();
            log(s);
            for (int k = 0; k < s.length(); k += 300) Beacon.send(s.substring(k, Math.min(s.length(), k + 300)));
        } catch (Throwable e) { Beacon.send("reportInstalled ex=" + e); }
    }

    // ---------------- 3. 安装 ----------------
    private void pickApk() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .setType("application/vnd.android.package-archive")
                    .addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(i, REQ_PICK_APK);
        } catch (Exception e) { log("文件选择器拉起失败: " + e); }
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
            if (archive != null && archive.packageName != null) { p.setAppPackageName(archive.packageName); log("APK 包名=" + archive.packageName); }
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

    // ---------------- 4. 直启 ----------------
    private void launchPkg(String pkg) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) {
                String msg = pkg + " 未安装（或没有启动入口）";
                log(msg); Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); Beacon.send("launch fail " + pkg); return;
            }
            startActivity(i);
            log("已启动 " + pkg); Beacon.send("launched " + pkg);
        } catch (Exception e) { log("启动失败: " + e); Toast.makeText(this, "启动失败: " + e, Toast.LENGTH_LONG).show(); Beacon.send("launch ex " + pkg + " " + e); }
    }
}

/* ---------- 顶层具名类（避免匿名类触发 d8 崩溃）---------- */
interface Sink { void log(String s); }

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

class Act implements Runnable {
    private final MainActivity a;
    private final int code;
    Act(MainActivity a, int code) { this.a = a; this.code = code; }
    @Override public void run() { a.doAction(code); }
}

class LogRun implements Runnable {
    private final MainActivity a;
    private final String s;
    LogRun(MainActivity a, String s) { this.a = a; this.s = s; }
    @Override public void run() { a.logUi(s); }
}
