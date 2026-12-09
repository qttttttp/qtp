package com.htserver;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Path;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 无障碍服务：高版本（API 24+）无需 root 即可模拟点击 / 滑动 / 长按 / 全局按键 / 文字输入。
 * 保持一个静态实例供命令分发器调用；是否已开启由 isReady() 判断。
 */
public class HtAccessibility extends AccessibilityService {
    private static HtAccessibility instance;

    // 最近一次前台窗口的包名与时间，用于验证 startActivity 是否真的把目标应用切到前台
    private static volatile String fgPkg = "";
    private static volatile long fgTime = 0;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        L.i("无障碍服务已连接（无 root 引擎可用）");
    }

    @Override
    public void onAccessibilityEvent(android.view.accessibility.AccessibilityEvent event) {
        // 顺带记录前台窗口包名：用于确认「应用开」是否真的把目标切到前台
        // （MIUI 拦截后台 startActivity 时不抛异常，仅靠返回值会误报成功）
        try {
            if (event != null && event.getEventType() == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                CharSequence p = event.getPackageName();
                if (p != null && p.length() > 0) {
                    fgPkg = p.toString();
                    fgTime = System.currentTimeMillis();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 等待指定包名的应用真正出现在前台窗口（由无障碍 window 状态事件确认）。
     * @param pkg 目标包名
     * @param timeoutMs 最长等待毫秒
     * @return true=确认到达前台
     */
    public static boolean waitForForeground(String pkg, long timeoutMs) {
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < timeoutMs) {
            String cur = fgPkg;
            long t = fgTime;
            if (pkg != null && pkg.equals(cur) && t > 0
                    && t >= start - 500) return true; // 事件在发起后到达（含 500ms 容差）
            try {
                Thread.sleep(80);
            } catch (InterruptedException ignored) {
            }
        }
        return false;
    }

    /** 最近一次观察到的前台包名（日志用）。 */
    public static String lastForegroundPkg() {
        return fgPkg;
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        instance = null;
        L.i("无障碍服务已断开");
        super.onDestroy();
    }

    /** 本服务的扁平组件名：com.htserver/com.htserver.HtAccessibility */
    public static String componentName(Context ctx) {
        return new ComponentName(ctx, HtAccessibility.class).flattenToString();
    }

    /**
     * 系统「无障碍」设置里是否真的勾选了本服务（读 Settings.Secure）。
     * 与 isReady() 不同：isReady 只看服务进程是否已连接。
     */
    public static boolean isEnabled(Context ctx) {
        try {
            String enabled = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null || enabled.length() == 0) return false;
            String full = componentName(ctx);
            // 兼容两种写法：com.htserver/.HtAccessibility 与 com.htserver/com.htserver.HtAccessibility
            String shortName = "com.htserver/." + HtAccessibility.class.getSimpleName();
            return enabled.contains(full) || enabled.contains(shortName);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 有 root 时直接把本服务写入系统无障碍启用列表（免用户在列表里翻找）。
     * 采用追加方式，不影响已开启的其他无障碍服务。返回是否成功。
     */
    public static boolean enableByRoot(Context ctx) {
        try {
            String full = componentName(ctx);
            String cur = Shell.exec("settings get secure enabled_accessibility_services", 3000);
            String val = cur == null ? "" : cur.trim();
            if (val.length() == 0 || "null".equalsIgnoreCase(val)) {
                val = full;
            } else if (!val.contains(full)) {
                val = val + ":" + full;
            }
            Shell.exec("settings put secure enabled_accessibility_services '" + val + "'", 4000);
            Shell.exec("settings put secure accessibility_enabled 1", 4000);
            L.i("root 已写入无障碍启用列表: " + val);
            return true;
        } catch (Throwable t) {
            L.e("root 开启无障碍失败: " + t);
            return false;
        }
    }

    public static boolean isReady() {
        return instance != null;
    }

    public static HtAccessibility get() {
        return instance;
    }

    //------------------------------------------------------------------
    // 手势（API 24+）
    //------------------------------------------------------------------
    public boolean tap(float x, float y) {
        if (Build.VERSION.SDK_INT < 24) return false;
        Path p = new Path();
        p.moveTo(x, y);
        return gesture(p, 90);
    }

    public boolean longPress(float x, float y, int durationMs) {
        if (Build.VERSION.SDK_INT < 24) return false;
        Path p = new Path();
        p.moveTo(x, y);
        return gesture(p, durationMs <= 0 ? 700 : durationMs);
    }

    public boolean swipe(float x1, float y1, float x2, float y2, int durationMs) {
        if (Build.VERSION.SDK_INT < 24) return false;
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        return gesture(p, durationMs <= 0 ? 300 : durationMs);
    }

    private boolean gesture(Path path, int durationMs) {
        if (Build.VERSION.SDK_INT < 24 || instance == null) return false;
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, durationMs);
        GestureDescription desc = new GestureDescription.Builder().addStroke(stroke).build();
        return dispatchGesture(desc, null, null);
    }

    //------------------------------------------------------------------
    // 全局动作（API 16+，部分动作需更高版本）
    //------------------------------------------------------------------
    public boolean globalAction(int action) {
        if (instance == null) return false;
        try {
            performGlobalAction(action);
            return true;
        } catch (Throwable t) {
            L.e("全局动作失败 " + action + ": " + t);
            return false;
        }
    }

    /** 文字输入：替换当前聚焦输入框的文本（API 21+）。 */
    public boolean inputText(String text) {
        return setText(text, false);
    }

    /**
     * 数字键输入（Tasker 式）：在当前文本后「追加」一个字符。
     * 客户端数字键逐位发送（十位+个位分两次），若用覆盖式 setText，
     * 输 "2" 再输 "1" 最终只剩 "1"；追加式才能拼成 "21"。
     */
    public boolean appendText(String text) {
        return setText(text, true);
    }

    private boolean setText(String text, boolean append) {
        if (instance == null || Build.VERSION.SDK_INT < 21) return false;
        try {
            AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (node == null) {
                // 退而求其次：从活动窗口里找有焦点的可编辑节点
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root != null) node = findEditable(root);
            }
            if (node == null) return false;
            Bundle args = new Bundle();
            String value = text;
            if (append) {
                CharSequence cur = node.getText();
                value = (cur == null ? "" : cur.toString()) + text;
            }
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
            boolean ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            node.recycle();
            return ok;
        } catch (Throwable t) {
            L.e("无障碍输入文字失败: " + t);
            return false;
        }
    }

    private static AccessibilityNodeInfo findEditable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isFocused() && node.isEditable()) return node;
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo r = findEditable(node.getChild(i));
            if (r != null) return r;
        }
        return null;
    }
}
