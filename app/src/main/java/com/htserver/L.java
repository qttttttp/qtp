package com.htserver;

import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/** 简易日志：同时写 Logcat 和内存缓冲（供界面实时查看）。 */
public final class L {
    private static final String TAG = "HtServer";
    private static final List<String> BUF = new ArrayList<String>();
    private static final int MAX = 300;

    private L() {}

    public static synchronized void i(String msg) {
        Log.i(TAG, msg);
        add("I " + msg);
    }

    public static synchronized void w(String msg) {
        Log.w(TAG, msg);
        add("W " + msg);
    }

    public static synchronized void e(String msg) {
        Log.e(TAG, msg);
        add("E " + msg);
    }

    private static void add(String s) {
        BUF.add(s);
        while (BUF.size() > MAX) BUF.remove(0);
    }

    public static synchronized String snapshot() {
        StringBuilder sb = new StringBuilder();
        for (String s : BUF) sb.append(s).append('\n');
        return sb.toString();
    }

    public static synchronized void clear() {
        BUF.clear();
    }
}
