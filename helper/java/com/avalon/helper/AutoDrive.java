package com.avalon.helper;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;

/**
 * 一次"进控制台跑命令"的完整动作（在后台线程里跑）。
 * 工程模式界面（反编译 /tmp/eng 得到）：
 *   主菜单 com.desaysv.dsvengmode.activity.MainActivity 是 5 列宫格，文字节点 "以太网检测" 点进去
 *   控制台 layout/activity_ethernet_check.xml：EditText id et_input、Button id btn_run（文字"运行"）、
 *   TextView tv_result（点运行后显示 running...）、tv_output
 */
class AutoDrive implements Runnable {
    static final String ENG_PKG = "com.desaysv.dsvengmode";
    static final String ENG_MAIN = "com.desaysv.dsvengmode.activity.MainActivity";
    static final String CMD = "sh /sdcard/c2/daemon.sh";
    private final AutoService s;
    AutoDrive(AutoService s) { this.s = s; }

    static void sleep(long ms) { try { Thread.sleep(ms); } catch (Exception ignore) {} }

    static AccessibilityNodeInfo root(AutoService s) { try { return s.getRootInActiveWindow(); } catch (Throwable t) { return null; } }

    static AccessibilityNodeInfo byId(AutoService s, String id) {
        AccessibilityNodeInfo r = root(s);
        if (r == null) return null;
        try {
            List<AccessibilityNodeInfo> l = r.findAccessibilityNodeInfosByViewId(ENG_PKG + ":id/" + id);
            return (l == null || l.isEmpty()) ? null : l.get(0);
        } catch (Throwable t) { return null; }
    }

    static AccessibilityNodeInfo byText(AutoService s, String text) {
        AccessibilityNodeInfo r = root(s);
        if (r == null) return null;
        try {
            List<AccessibilityNodeInfo> l = r.findAccessibilityNodeInfosByText(text);
            if (l == null) return null;
            for (AccessibilityNodeInfo n : l) if (n.getText() != null && text.equals(n.getText().toString())) return n;
            return l.isEmpty() ? null : l.get(0);
        } catch (Throwable t) { return null; }
    }

    static AccessibilityNodeInfo firstOfClass(AccessibilityNodeInfo n, String cls) {
        if (n == null) return null;
        if (cls.equals(n.getClassName())) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = firstOfClass(n.getChild(i), cls);
            if (c != null) return c;
        }
        return null;
    }

    static AccessibilityNodeInfo firstScrollable(AccessibilityNodeInfo n) {
        if (n == null) return null;
        if (n.isScrollable() && n.getChildCount() > 0) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = firstScrollable(n.getChild(i));
            if (c != null) return c;
        }
        return null;
    }

    static boolean click(AccessibilityNodeInfo n) {
        if (n == null) return false;
        try {
            if (n.isClickable()) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            AccessibilityNodeInfo p = n.getParent();
            if (p != null && p.isClickable()) return p.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            return false;
        } catch (Throwable t) { return false; }
    }

    static String textOf(AccessibilityNodeInfo n) { return n == null || n.getText() == null ? "" : n.getText().toString(); }

    /** 手机自检（只在测试包 com.avalon.autotest 里调用）：对自己的界面验证 找节点/填文本/点击/读结果 四件事 */
    static void selfTest(AutoService s) {
        StringBuilder log = new StringBuilder("SELFTEST");
        try {
            s.startActivity(new Intent(s, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            AccessibilityNodeInfo et = null;
            for (int k = 0; k < 16 && et == null; k++) { sleep(500); et = firstOfClass(root(s), "android.widget.EditText"); }
            if (et == null) throw new Exception("没找到输入框");
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "selftest-ok");
            boolean setOk = et.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
            sleep(300);
            log.append(" 填文本=").append(setOk).append(" 读回=[").append(textOf(firstOfClass(root(s), "android.widget.EditText"))).append(']');
            AccessibilityNodeInfo btn = byText(s, "取文件小包");   // 工具页卡片标题
            log.append(" 找按钮=").append(btn != null);
            boolean c = click(btn);
            sleep(800);
            log.append(" 点击=").append(c).append(" 点击后日志=[").append(textOf(byText(s, "未安装"))).append(']');
            s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        } catch (Throwable t) {
            log.append(" 异常: ").append(t);
        }
        Wl.appendLog(s, log.toString());
    }

    @Override public void run() {
        StringBuilder log = new StringBuilder();
        try {
            // 1. 打开工程模式主菜单
            s.startActivity(new Intent().setClassName(ENG_PKG, ENG_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            log.append(" 已打开工程模式");
            // 2. 找「以太网检测」，找不到就往下滚
            AccessibilityNodeInfo item = null;
            for (int k = 0; k < 24 && item == null; k++) {
                sleep(500);
                item = byText(s, "以太网检测");
                if (item == null) {
                    AccessibilityNodeInfo sc = firstScrollable(root(s));
                    if (sc != null) sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                }
            }
            if (item == null) throw new Exception("菜单里没找到 以太网检测");
            if (!click(item)) throw new Exception("点「以太网检测」失败");
            log.append(" 已点菜单项");
            // 3. 等控制台的输入框出现
            AccessibilityNodeInfo et = null;
            for (int k = 0; k < 16 && et == null; k++) {
                sleep(500);
                et = byId(s, "et_input");
                if (et == null) et = firstOfClass(root(s), "android.widget.EditText");
            }
            if (et == null) throw new Exception("控制台没出现");
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, CMD);
            boolean setOk = et.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
            sleep(300);
            String now = textOf(byId(s, "et_input"));
            log.append(" 填命令=").append(setOk).append(" 内容=").append(now);
            // 4. 点「运行」
            AccessibilityNodeInfo btn = byId(s, "btn_run");
            if (btn == null) btn = byText(s, "运行");
            boolean runOk = click(btn);
            sleep(2500);
            log.append(" 点运行=").append(runOk).append(" 状态=").append(textOf(byId(s, "tv_result")));
            // 5. 回桌面
            sleep(1500);
            s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        } catch (Throwable t) {
            log.append(" 异常: ").append(t);
        }
        Wl.appendLog(s, "AUTO" + log);
        Beacon.send("auto drive:" + log);
    }
}
