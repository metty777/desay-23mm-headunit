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

    void tick() {
        long age = BridgeLoop.heartbeatAge();
        long now = System.currentTimeMillis();
        if (age < 120) {
            // 守护进程活着：什么都不做
            h.postDelayed(new AutoTick(this), 60000);
            return;
        }
        if (now - lastTry < 240000) {
            // 刚试过还没成功：4 分钟内不重复折腾屏幕
            h.postDelayed(new AutoTick(this), 30000);
            return;
        }
        lastTry = now;
        Wl.appendLog(this, "AUTO 守护心跳停了 " + age + "s → 自动进控制台拉起");
        Beacon.send("auto: daemon stale " + age + "s, driving console");
        try { BridgeService.prepare(); } catch (Exception ignore) {}
        new Thread(new AutoDrive(this)).start();
        h.postDelayed(new AutoTick(this), 60000);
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
