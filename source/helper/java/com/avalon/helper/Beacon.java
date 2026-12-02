package com.avalon.helper;

import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/** 向网关回传信标：http://toyota23mm-ota.desaysv-iov.com/__beacon?d=...（该域名被网关 DNS 劫持到手机） */
public class Beacon implements Runnable {
    private final String msg;
    private Beacon(String msg) { this.msg = msg; }
    public static void send(String msg) {
        try { new Thread(new Beacon(msg)).start(); } catch (Exception ignore) {}
    }
    @Override public void run() {
        try {
            URL u = new URL("http://toyota23mm-ota.desaysv-iov.com/__beacon?d=" + URLEncoder.encode("HELPER " + msg, "UTF-8"));
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(3000); c.setReadTimeout(3000);
            c.getResponseCode(); c.disconnect();
        } catch (Exception ignore) {}
    }
}
