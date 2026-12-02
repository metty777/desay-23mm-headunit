package com.avalon.helper;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

/**
 * 无障碍服务（装在取文件小包 com.avalon.puller 里）：让守护进程在冷启动后也能自己起来，不用再手动进控制台敲命令。
 * 逻辑：每分钟看一次守护心跳 /sdcard/c2d/hb；超过 120 秒没跳，就自动：
 *   打开工程模式主菜单 → 点「以太网检测」→ 在输入框填 "sh /sdcard/c2/daemon.sh" → 点「运行」→ 回桌面
 * 工程模式（uid 1000）的命令页不导出，第三方应用拉不起来，只能这样用无障碍点进去。
 * 启用方式（任选其一）：车机 设置→无障碍 打开 "Avalon自动守护"；或守护进程执行
 *   cmd settings put secure enabled_accessibility_services com.avalon.puller/com.avalon.helper.AutoService
 *   cmd settings put secure accessibility_enabled 1
 */
public class AutoService extends AccessibilityService {
    static AutoService inst = null;
    Handler h;
    long lastTry = 0;

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        inst = this;
        h = new Handler(Looper.getMainLooper());
        Wl.appendLog(this, "AUTO 无障碍服务已连接");
        Beacon.send("AutoService connected");
        if ("com.avalon.autotest".equals(getPackageName())) new Thread(new AutoSelfTest(this)).start();
        h.postDelayed(new AutoTick(this), 5000);
    }

    @Override public void onAccessibilityEvent(android.view.accessibility.AccessibilityEvent e) {}
    @Override public void onInterrupt() {}

    @Override public boolean onUnbind(Intent i) {
        inst = null;
        Wl.appendLog(this, "AUTO 无障碍服务被解绑");
        return super.onUnbind(i);
    }

    @Override public void onDestroy() { inst = null; super.onDestroy(); }

    /** 守护心跳停多久算"死了"。守护执行一条长命令时心跳也会停，所以不能设得太短 */
    static final long STALE_MS = 60000;
    /** 两次尝试之间的最小间隔（刚失败就马上重试只会反复折腾屏幕） */
    static final long RETRY_MS = 90000;
    /** 平时的检查周期。冷启动后防火墙默认开着，越早把守护拉起来第三方应用越早有网 */
    static final long TICK_MS = 20000;

    /** 系统事件（开机 / 重装）时让服务立刻检查一次，不用等下一个周期 */
    static void kick() {
        AutoService s = inst;
        if (s != null && s.h != null) s.h.post(new AutoTick(s));
    }

    void tick() {
        long age = BridgeLoop.heartbeatAge();
        long now = System.currentTimeMillis();
        if (age * 1000 < STALE_MS) {
            // 守护进程活着：什么都不做
            h.postDelayed(new AutoTick(this), TICK_MS);
            return;
        }
        if (now - lastTry < RETRY_MS) {
            // 刚试过还没成功：等一会再试
            h.postDelayed(new AutoTick(this), TICK_MS);
            return;
        }
        lastTry = now;
        Wl.appendLog(this, "AUTO 守护心跳停了 " + age + "s → 自动进控制台拉起");
        Beacon.send("auto: daemon stale " + age + "s, driving console");
        try { BridgeService.prepare(); } catch (Exception ignore) {}
        new Thread(new AutoDrive(this)).start();
        h.postDelayed(new AutoTick(this), TICK_MS);
    }
}

class AutoTick implements Runnable {
    private final AutoService s;
    AutoTick(AutoService s) { this.s = s; }
    @Override public void run() { try { s.tick(); } catch (Throwable t) { Wl.appendLog(s, "AUTO tick 异常 " + t); } }
}

class AutoSelfTest implements Runnable {
    private final AutoService s;
    AutoSelfTest(AutoService s) { this.s = s; }
    @Override public void run() { AutoDrive.sleep(2000); AutoDrive.selfTest(s); }
}
