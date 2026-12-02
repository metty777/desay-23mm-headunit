package com.avalon.helper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import java.util.ArrayList;

/** 前台服务：在 Receiver 拉不起界面的情况下，至少把加白名单做完（Service 里允许 bindService） */
public class WlService extends Service {
    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && android.os.Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel("wl", "白名单助手", NotificationManager.IMPORTANCE_LOW));
            }
            Notification n = new Notification.Builder(this, "wl").setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("白名单助手").setContentText("正在写入车机管家白名单").build();
            startForeground(1, n);
        } catch (Exception e) {
            Wl.appendLog(this, "SERVICE startForeground 失败: " + e);
        }
        ArrayList<String> extra = new ArrayList<>();
        extra.add(MainActivity.SHAFA);
        extra.add("com.avalon.gateway");
        Wl.appendLog(this, "SERVICE 启动 → 加白名单");
        Beacon.send("service started");
        Wl.add(this, Wl.collect(this, extra), new FileSink(this), new StopRun(this));
        return START_NOT_STICKY;
    }
}

class StopRun implements Runnable {
    private final Service s;
    StopRun(Service s) { this.s = s; }
    @Override public void run() { try { s.stopSelf(); } catch (Exception ignore) {} }
}
