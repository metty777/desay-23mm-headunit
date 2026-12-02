package com.avalon.helper;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/** 未捕获异常：先把异常类型+栈顶同步发给网关，再交给系统默认处理（车机上看不到 logcat，只能这样拿崩溃原因） */
public class CrashHandler implements Thread.UncaughtExceptionHandler {
    private final Thread.UncaughtExceptionHandler def;
    public CrashHandler(Thread.UncaughtExceptionHandler def) { this.def = def; }
    @Override public void uncaughtException(Thread t, Throwable e) {
        try {
            StringBuilder sb = new StringBuilder("CRASH " + e);
            StackTraceElement[] st = e.getStackTrace();
            for (int i = 0; i < Math.min(6, st.length); i++) sb.append(" | ").append(st[i].getClassName().replaceAll(".*\\.", "")).append('.').append(st[i].getMethodName()).append(':').append(st[i].getLineNumber());
            Throwable c = e.getCause(); if (c != null) sb.append(" CAUSE ").append(c);
            HttpURLConnection conn = (HttpURLConnection) new URL("http://toyota23mm-ota.desaysv-iov.com/__beacon?d=" + URLEncoder.encode("HELPER " + sb, "UTF-8")).openConnection();
            conn.setConnectTimeout(2000); conn.setReadTimeout(2000); conn.connect(); conn.getResponseCode(); conn.disconnect();
        } catch (Throwable ignore) {}
        if (def != null) def.uncaughtException(t, e);
    }
}
