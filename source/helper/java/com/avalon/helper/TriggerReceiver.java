package com.avalon.helper;

import android.content.BroadcastReceiver;
import android.content.BroadcastReceiver.PendingResult;
import android.content.Context;
import android.content.Intent;

/**
 * 系统事件触发：装上/重装、U盘挂载、语言/时间变化、开机 → 起前台服务 + 静默拉起守护循环（不弹任何界面）
 * 另外接收助手包（com.autoai.appstore）发来的三个指令（显式广播到本包）：
 *   ACTION_WAKE    把命令桥服务拉起来（它带着"新装应用自动白名单"的接收器），不弹界面
 *   ACTION_NETFIX  写 /sdcard/c2/netfix 标记 → 守护循环重新关闭防火墙
 *   ACTION_CMD     把 extra "cmd" 里的命令直接交给守护循环执行
 */
public class TriggerReceiver extends BroadcastReceiver {
    public TriggerReceiver() {}
    // 注意：Receiver 的 onReceive 里不允许 bindService（ReceiverCallNotAllowedException，手机实测），
    // 所以这里只负责拉起界面（targetSdk 28 允许后台启动），加白名单由 MainActivity.onCreate 完成。
    @Override public void onReceive(final Context ctx, Intent intent) {
        String act = intent == null ? "null" : intent.getAction();
        if (MainActivity.ACTION_WAKE.equals(act) || MainActivity.ACTION_NETFIX.equals(act) || MainActivity.ACTION_CMD.equals(act)) {
            Wl.appendLog(ctx, "TRIGGER " + act);
            Beacon.send("receiver " + act);
            try {
                if (MainActivity.ACTION_NETFIX.equals(act)) BridgeService.flag(BridgeService.NETFIX);
                if (MainActivity.ACTION_CMD.equals(act)) {
                    String cmd = intent.getStringExtra("cmd");
                    if (cmd != null && !cmd.trim().isEmpty()) BridgeService.runCommand(cmd.trim());
                }
            } catch (Throwable e) { Wl.appendLog(ctx, "TRIGGER 处理指令失败: " + e); }
            try { ctx.startForegroundService(new Intent(ctx, BridgeService.class)); Wl.appendLog(ctx, "TRIGGER 已请求命令桥服务"); }
            catch (Throwable e) { Wl.appendLog(ctx, "TRIGGER 命令桥启动失败: " + e); }
            return;   // 这三种是指令，不弹界面
        }
        Wl.appendLog(ctx, "TRIGGER " + act + (intent != null && intent.getData() != null ? " data=" + intent.getData() : ""));
        Beacon.send("receiver " + act);
        try { ctx.startForegroundService(new Intent(ctx, WlService.class)); Wl.appendLog(ctx, "TRIGGER 已请求前台服务"); }
        catch (Exception e) { Wl.appendLog(ctx, "TRIGGER 前台服务失败: " + e); }
        // 命令桥不依赖界面：开机/重装后直接拉起服务（守护服务里声明了 BridgeService；助手包没声明会失败，忽略）
        try { ctx.startForegroundService(new Intent(ctx, BridgeService.class)); Wl.appendLog(ctx, "TRIGGER 已请求命令桥"); }
        catch (Throwable e) { Wl.appendLog(ctx, "TRIGGER 命令桥启动跳过: " + e); }
        // 开机 / 重装后守护循环不在了：静默拉起（不弹任何界面；uid10046 环境下跑保活心跳模式，
        // 防火墙自愈等 uid1000 功能由工程模式手动跑一次 daemon.sh 恢复）
        try { BridgeService.ensureDaemon(ctx); Wl.appendLog(ctx, "TRIGGER 已静默拉起守护"); }
        catch (Throwable e) { Wl.appendLog(ctx, "TRIGGER 守护静默拉起失败: " + e); }
    }
}
