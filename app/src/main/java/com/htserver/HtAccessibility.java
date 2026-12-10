package com.htserver;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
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
    // 截屏（API 30+，免 MediaProjection 授权）
    //------------------------------------------------------------------

    /** 截图压缩放在独立线程，避免阻塞系统回调线程（PNG 编码可能要几百毫秒）。 */
    private static final java.util.concurrent.Executor SHOT_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private static volatile long lastShotMs = 0;

    /**
     * 无障碍截屏：**完全不需要 MediaProjection 授权**。
     *
     * 这是本项目的首选免授权截图方案：无障碍服务由用户在系统设置里开启一次，
     * 此后开机自启、服务重启都持续有效；而 MediaProjection 的令牌是进程内静态变量，
     * 进程被系统回收后必丢，导致「每次都要重新点截屏授权」。
     *
     * 限制：
     *  - 需要 Android 11 (API 30) 及以上；
     *  - 系统有调用频率限制（约每 300~500ms 一次），过于频繁会返回
     *    ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT，这里会稍等重试一次；
     *  - 同样无法截取带 FLAG_SECURE 的界面（系统级限制，任何非 root 方案都一样）。
     *
     * @param timeoutMs 等待回调的最长毫秒
     * @return PNG 字节；不可用/失败返回 null
     */
    public static byte[] screenshotPng(int timeoutMs) {
        if (Build.VERSION.SDK_INT < 30 || instance == null) return null;
        long now = System.currentTimeMillis();
        long gap = now - lastShotMs;
        if (gap < 400) { // 主动节流，别硬撞系统间隔限制
            try { Thread.sleep(400 - gap); } catch (InterruptedException ignored) {}
        }
        byte[] png = shotOnce(timeoutMs);
        if (png == null) {
            // 常见原因是频率限制（ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT = 3）
            try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            png = shotOnce(timeoutMs);
        }
        if (png != null) lastShotMs = System.currentTimeMillis();
        return png;
    }

    @android.annotation.TargetApi(30)
    private static byte[] shotOnce(int timeoutMs) {
        final HtAccessibility svc = instance;
        if (svc == null) return null;
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final byte[][] out = {null};
        final String[] err = {null};
        try {
            svc.takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    SHOT_EXEC,
                    new AccessibilityService.TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(AccessibilityService.ScreenshotResult result) {
                            android.hardware.HardwareBuffer hb = null;
                            try {
                                hb = result.getHardwareBuffer();
                                android.graphics.Bitmap hw =
                                        android.graphics.Bitmap.wrapHardwareBuffer(hb, result.getColorSpace());
                                if (hw == null) throw new IllegalStateException("wrapHardwareBuffer 返回 null");
                                // 硬件位图不能直接 compress，先拷成软件位图
                                android.graphics.Bitmap soft =
                                        hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                                if (soft == null) throw new IllegalStateException("copy 到软件位图失败");
                                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                                soft.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos);
                                byte[] png = bos.toByteArray();
                                if (png.length > 64) out[0] = png;
                                soft.recycle();
                                hw.recycle();
                            } catch (Throwable t) {
                                err[0] = String.valueOf(t);
                            } finally {
                                if (hb != null) {
                                    try { hb.close(); } catch (Throwable ignored) {}
                                }
                                latch.countDown();
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            err[0] = "code=" + errorCode;
                            latch.countDown();
                        }
                    });
        } catch (Throwable t) {
            L.w("无障碍截屏调用失败: " + t);
            return null;
        }
        try {
            latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        if (out[0] == null) {
            L.w("无障碍截屏未返回画面（" + (err[0] == null ? "超时" : err[0]) + "）");
        }
        return out[0];
    }

    /** 无障碍截屏通道是否可用（用于能力检测展示）。 */
    public static boolean canShot() {
        return Build.VERSION.SDK_INT >= 30 && instance != null;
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

    /**
     * 回到桌面（全局动作 HOME）。
     * 用于「关闭前台应用」：先让它退到后台，killBackgroundProcesses 才会生效——
     * 这样既不用跳系统设置页点「强行停止」，也不会闪一下设置界面。
     */
    public static boolean goHome() {
        if (instance == null) return false;
        try {
            boolean ok = instance.performGlobalAction(GLOBAL_ACTION_HOME);
            L.i("已按 HOME 回桌面: " + ok);
            return ok;
        } catch (Throwable t) {
            L.e("HOME 失败: " + t);
            return false;
        }
    }

    /** 文字输入：替换当前聚焦输入框的文本（API 21+）。 */
    public boolean inputText(String text) {
        return setText(text, false);
    }

    /**
     * 整段替换焦点输入框的文本（静态入口，供「实时同步输入」使用）。
     *
     * ACTION_SET_TEXT 是**整体替换**语义，因此可以直接处理新增、删除、中间插入——
     * 无 root 时这是唯一可靠的「删除字符」手段（KEYCODE_DEL=67 属于系统级按键，注入会被拒）。
     *
     * @return true=已写入；false=无障碍未连接/没有聚焦的可编辑输入框
     */
    public static boolean setTextExact(String text) {
        HtAccessibility s = instance;
        if (s == null) return false;
        return s.setText(text == null ? "" : text, false);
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

    //------------------------------------------------------------------
    // 关闭应用（无 root 最彻底的方式）
    //------------------------------------------------------------------

    /**
     * 通过系统「应用详情」页的「强行停止」按钮关闭应用。
     *
     * 为什么需要它：`ActivityManager.killBackgroundProcesses()` 只能结束**后台**进程，
     * 对正在前台的电视应用无效；部分 ROM 上即使加了权限也不生效。
     * 而设置页的「强行停止」是系统级操作，任何应用都能被它停掉。
     *
     * 代价：电视会短暂切到设置页（约 2~4 秒）再自动返回，无法避免。
     *
     * @return true=点到了「强行停止」（不一定 100% 已停，但通常生效）
     */
    public static boolean forceStopBySettings(Context ctx, String pkg) {
        final HtAccessibility svc = instance;
        if (svc == null || pkg == null || pkg.length() == 0) return false;
        try {
            Intent it = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            it.setData(android.net.Uri.parse("package:" + pkg));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ctx.startActivity(it);
            L.i("已打开应用详情页，准备强行停止: " + pkg);
        } catch (Throwable t) {
            L.e("打开应用详情页失败: " + t);
            return false;
        }

        // 等页面渲染并找按钮（最多 4 秒；电视上设置页加载偏慢）
        AccessibilityNodeInfo btn = null;
        long end = System.currentTimeMillis() + 4000;
        while (System.currentTimeMillis() < end) {
            btn = findByTexts(svc.getRootInActiveWindow(),
                    "强行停止", "强制停止", "强制关闭", "结束运行", "Force stop", "FORCE STOP");
            if (btn != null) break;
            try { Thread.sleep(150); } catch (InterruptedException ignored) {}
        }
        if (btn == null) {
            L.w("应用详情页未找到「强行停止」按钮（ROM 文案不同或页面未加载完）");
            return false;
        }
        // 按钮置灰 = 应用本来就没在运行，等同于已关闭
        try {
            if (!btn.isEnabled()) {
                L.i("「强行停止」按钮不可用，说明该应用已处于停止状态");
                try { btn.recycle(); } catch (Throwable ignored) {}
                return true;
            }
        } catch (Throwable ignored) {}
        boolean clicked = clickNode(btn);
        try { btn.recycle(); } catch (Throwable ignored) {}
        L.i("已点击「强行停止」: " + clicked);

        // 二次确认对话框（"要强行停止此应用吗？"）
        try { Thread.sleep(600); } catch (InterruptedException ignored) {}
        AccessibilityNodeInfo okBtn = findByTexts(svc.getRootInActiveWindow(),
                "确定", "确认", "是", "OK", "好的");
        if (okBtn != null) {
            boolean c2 = clickNode(okBtn);
            try { okBtn.recycle(); } catch (Throwable ignored) {}
            L.i("已确认强行停止: " + c2);
        } else {
            L.w("未找到确认按钮（部分 ROM 点击即生效，无二次确认）");
        }
        try { Thread.sleep(500); } catch (InterruptedException ignored) {}
        // 退回原来的界面
        try { svc.performGlobalAction(GLOBAL_ACTION_BACK); } catch (Throwable ignored) {}
        return clicked;
    }

    /** 点击节点；自身不可点击时向上找可点击的父节点（按钮文字常在 TextView 上）。 */
    private static boolean clickNode(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < 6 && cur != null; i++) {
            try {
                if (cur.isClickable()) return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            } catch (Throwable ignored) {}
            try { cur = cur.getParent(); } catch (Throwable t) { break; }
        }
        return false;
    }

    /** 按多个候选文案查找节点（兼容不同厂商的翻译）。 */
    private static AccessibilityNodeInfo findByTexts(AccessibilityNodeInfo root, String... texts) {
        if (root == null) return null;
        for (String t : texts) {
            java.util.List<AccessibilityNodeInfo> list;
            try {
                list = root.findAccessibilityNodeInfosByText(t);
            } catch (Throwable e) {
                list = null;
            }
            if (list == null || list.isEmpty()) continue;
            for (AccessibilityNodeInfo n : list) {
                if (n == null) continue;
                try {
                    if (n.isClickable() || hasClickableParent(n)) return n;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static boolean hasClickableParent(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo p;
        try { p = n.getParent(); } catch (Throwable t) { return false; }
        for (int i = 0; i < 5 && p != null; i++) {
            try { if (p.isClickable()) return true; } catch (Throwable ignored) {}
            try { p = p.getParent(); } catch (Throwable t) { return false; }
        }
        return false;
    }
}
