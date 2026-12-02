package com.avalon.helper;

import android.content.BroadcastReceiver;
import android.content.BroadcastReceiver.PendingResult;
import android.content.Context;
import android.content.Intent;
import java.util.ArrayList;

/** 系统事件触发：装上/重装、U盘挂载、语言/时间变化、开机 → 加白名单 → 拉起自己 */
public class TriggerReceiver extends BroadcastReceiver {
    public TriggerReceiver() {}
    // 注意：Receiver 的 onReceive 里不允许 bindService（ReceiverCallNotAllowedException，手机实测），
    // 所以这里只负责拉起界面（targetSdk 28 允许后台启动），加白名单由 MainActivity.onCreate 完成。
    @Override public void onReceive(final Context ctx, Intent intent) {
        String act = intent == null ? "null" : intent.getAction();
        Wl.appendLog(ctx, "TRIGGER " + act + (intent != null && intent.getData() != null ? " data=" + intent.getData() : ""));
        Beacon.send("receiver " + act);
        try { ctx.startForegroundService(new Intent(ctx, WlService.class)); Wl.appendLog(ctx, "TRIGGER 已请求前台服务"); }
        catch (Exception e) { Wl.appendLog(ctx, "TRIGGER 前台服务失败: " + e); }
        // 命令桥不依赖界面：开机/重装后直接拉起服务（取文件小包里声明了 BridgeService；助手包没声明会失败，忽略）
        try { ctx.startForegroundService(new Intent(ctx, BridgeService.class)); Wl.appendLog(ctx, "TRIGGER 已请求命令桥"); }
        catch (Throwable e) { Wl.appendLog(ctx, "TRIGGER 命令桥启动跳过: " + e); }
        new StartUi(ctx, null).run();
    }
}


