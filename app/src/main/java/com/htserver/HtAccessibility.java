package com.htserver;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;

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

        // 兜底自启：厂商「应用启动管理」会拦截 BOOT_COMPLETED
        // （华为 SmartControl 直接记 startupResult=0 丢弃），BootReceiver 永远不执行，
        // HtService 也就不启动、端口全不通。但无障碍服务是系统开机后
        // 主动 bind 的，进程必然被拉起，这里顺带把 HtService 拉起。
        if (HtService.get() == null && !Prefs.userStopped(this)) {
            try {
                HtService.start(this);
                L.i("已由无障碍连接顺带拉起 HtService（绕过厂商开机广播拦截）");
            } catch (Throwable t) {
                L.w("无障碍顺带拉起 HtService 失败: " + t);
            }
        }
        // v120: 开机后无障碍服务被系统绑定时，若已开启桌面接管，直接把 ht 桌面拉到前台
        if (isTakeoverEnabled(this)) {
            try {
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override public void run() {
                        if (isTakeoverEnabled(HtAccessibility.this)) bringLauncherFront(HtAccessibility.this);
                    }
                }, 1500L);
            } catch (Throwable ignored) {}
        }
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
                    maybeTakeoverHome(fgPkg);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    //------------------------------------------------------------------
    // v120: 华为 EMUI 9 桌面接管（系统封锁第三方默认桌面时的替代方案）
    //------------------------------------------------------------------
    private static final String HOME_PREFS = "ht_launcher";
    private static final String KEY_TAKEOVER = "takeover_home";
    private static volatile long lastTakeoverMs = 0;
    private static volatile long suppressTakeoverUntil = 0;

    /** 桌面接管开关：EMUI 9 上 pm/cmd 均被 PMS 白名单拒绝，改由无障碍把 ht 桌面拉回前台。 */
    public static boolean isTakeoverEnabled(Context ctx) {
        try {
            return ctx.getSharedPreferences(HOME_PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_TAKEOVER, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void setTakeoverEnabled(Context ctx, boolean on) {
        try {
            ctx.getSharedPreferences(HOME_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_TAKEOVER, on).commit();
        } catch (Throwable ignored) {}
        if (on) {
            lastTakeoverMs = 0;
            suppressTakeoverUntil = 0;
        }
    }

    /** 主动按 HOME 回系统桌面时短暂抑制接管（例如「关闭前台应用」流程）。 */
    public static void suppressTakeover(long ms) {
        suppressTakeoverUntil = System.currentTimeMillis() + ms;
    }

    /** 把 ht 桌面拉到前台（singleTask 复用已有实例，不会叠多个桌面）。 */
    public static void bringLauncherFront(Context ctx) {
        try {
            Intent it = new Intent(Intent.ACTION_MAIN);
            it.addCategory(Intent.CATEGORY_HOME);
            it.setComponent(new ComponentName(ctx, LauncherActivity.class));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ctx.startActivity(it);
            lastTakeoverMs = System.currentTimeMillis();
        } catch (Throwable t) {
            L.w("拉起 ht 桌面失败: " + t);
        }
    }

    /** 检测到系统桌面切到前台时自动拉回 ht 桌面；只接管桌面类包，节流 1.2s 防抖。 */
    private void maybeTakeoverHome(String pkg) {
        if (!isTakeoverEnabled(this) || pkg == null || pkg.length() == 0) return;
        if (getPackageName().equals(pkg)) return;
        String low = pkg.toLowerCase(java.util.Locale.US);
        if (!(low.contains("launcher") || low.contains("desktop") || low.contains("home"))) return;
        long now = System.currentTimeMillis();
        if (now < suppressTakeoverUntil || now - lastTakeoverMs < 1200L) return;
        lastTakeoverMs = now; // 先占位防止事件重入
        L.i("桌面接管: 检测到 " + pkg + " 到前台，拉起 ht 桌面");
        bringLauncherFront(this);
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
    // 方向键替代（无 root 无法注入 Dpad keyevent，这里用无障碍三级替代）
    //------------------------------------------------------------------
    /**
     * 朝 dx/dy 方向把 View 焦点挪一格。
     *
     * 原理：View.performAccessibilityAction(ACTION_FOCUS) 内部就是 requestFocus()，
     * 所以只要在无障碍树里找到「几何位置在该方向上、同轴最近」的节点并执行 ACTION_FOCUS，
     * 焦点就真的转移过去了——语义等同遥控器方向键，而不是「点一下屏幕」。
     *
     * 局限：Compose 等自绘界面若没有暴露 focusable 节点会返回 false，由调用方降级为滚动。
     */
    public boolean focusMove(int dx, int dy) {
        if (instance == null) return false;
        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable t) {
            return false;
        }
        if (root == null) return false;

        ArrayList<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collect(root, nodes, 0, true);

        AccessibilityNodeInfo cur = null;
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i).isFocused()) {
                cur = nodes.get(i);
                break;
            }
        }
        if (cur == null) {
            try {
                cur = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
            } catch (Throwable ignored) {
            }
        }
        if (cur == null) return false;

        Rect cr = new Rect();
        cur.getBoundsInScreen(cr);
        int ox = cr.centerX(), oy = cr.centerY();

        AccessibilityNodeInfo best = null;
        double bestScore = Double.MAX_VALUE;
        Rect br = new Rect();
        for (int i = 0; i < nodes.size(); i++) {
            AccessibilityNodeInfo n = nodes.get(i);
            if (n == cur || n.equals(cur)) continue;
            n.getBoundsInScreen(br);
            if (br.width() <= 0 || br.height() <= 0) continue;
            // 跳过「包住当前焦点」的祖先容器：它中心常与焦点重合，会把焦点抢回去
            if (br.contains(ox, oy)) continue;
            int cx = br.centerX(), cy = br.centerY();
            int pri;
            if (dy < 0) {
                if (cy >= oy - 8) continue;
                pri = oy - cy;
            } else if (dy > 0) {
                if (cy <= oy + 8) continue;
                pri = cy - oy;
            } else if (dx < 0) {
                if (cx >= ox - 8) continue;
                pri = ox - cx;
            } else {
                if (cx <= ox + 8) continue;
                pri = cx - ox;
            }
            // 主轴距离优先，垂直于方向的偏移按 2 倍计入，避免斜着跳到别的行
            int sec = (dy != 0) ? Math.abs(cx - ox) : Math.abs(cy - oy);
            double score = pri + sec * 2.0;
            if (score < bestScore) {
                bestScore = score;
                best = n;
            }
        }
        if (best == null) return false;
        try {
            boolean ok = best.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            if (ok) best.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS);
            L.i("方向键·焦点移动 " + (ok ? "成功" : "失败") + " score=" + (int) bestScore);
            return ok;
        } catch (Throwable t) {
            L.w("焦点移动失败: " + t);
            return false;
        }
    }

    /** 确定键替代：点击当前焦点节点（焦点项自身不可点时向上找可点祖先）。 */
    public boolean clickFocused() {
        if (instance == null) return false;
        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable t) {
            return false;
        }
        if (root == null) return false;
        AccessibilityNodeInfo cur = null;
        ArrayList<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collect(root, nodes, 0, true);
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i).isFocused()) {
                cur = nodes.get(i);
                break;
            }
        }
        if (cur == null) {
            try {
                cur = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
            } catch (Throwable ignored) {
            }
        }
        AccessibilityNodeInfo n = cur;
        int hop = 0;
        while (n != null && hop++ < 6) {
            try {
                if (n.isClickable() && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            } catch (Throwable ignored) {
            }
            try {
                n = n.getParent();
            } catch (Throwable t) {
                n = null;
            }
        }
        return false;
    }

    /** 方向键降级通道：让可滚动容器滚一屏。dir: 0上 1下 2左 3右 */
    public boolean scrollDir(int dir) {
        if (instance == null) return false;
        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable t) {
            return false;
        }
        if (root == null) return false;
        int action = scrollAction(dir);

        // 先沿当前无障碍焦点的祖先链找，尽量滚「用户正在看的那个列表」
        AccessibilityNodeInfo f = null;
        try {
            f = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
        } catch (Throwable ignored) {
        }
        AccessibilityNodeInfo n = f;
        int hop = 0;
        while (n != null && hop++ < 12) {
            try {
                if (n.isScrollable() && n.performAction(action)) {
                    L.i("方向键·滚动成功(焦点祖先链)");
                    return true;
                }
            } catch (Throwable ignored) {
            }
            try {
                n = n.getParent();
            } catch (Throwable t) {
                n = null;
            }
        }

        // 焦点不在滚动容器里（TV 焦点导航常见）：退而全树找第一个能响应的可滚动节点
        ArrayList<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all, 0, false);
        for (int i = 0; i < all.size(); i++) {
            try {
                AccessibilityNodeInfo c = all.get(i);
                if (c.isScrollable() && c.performAction(action)) {
                    L.i("方向键·滚动成功(全树第 " + i + " 个)");
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 方向键最后兜底：在屏幕中部划一下（TV 应用大多不响应触摸，权重最低）。 */
    public boolean swipeGesture(int dir) {
        if (instance == null || Build.VERSION.SDK_INT < 24) return false;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float w = dm.widthPixels, h = dm.heightPixels;
        float cx = w / 2f, cy = h / 2f;
        float dx = 0, dy = 0;
        if (dir == 0) dy = h * 0.28f;        // 「上」= 想看上面的内容 → 手指向下滑
        else if (dir == 1) dy = -h * 0.28f;  // 「下」= 想看下面的内容 → 手指向上滑
        else if (dir == 2) dx = w * 0.30f;   // 「左」= 手指向右滑
        else dx = -w * 0.30f;
        return swipe(cx - dx / 2, cy - dy / 2, cx + dx / 2, cy + dy / 2, 260);
    }

    /**
     * 亮度手势：OK影视 / FongMi 播放器全屏时，屏幕**左侧**上下滑 = 调亮度
     * （右侧上下滑是音量；水平滑是进度，所以必须纯竖直、且落在左侧 1/4 内）。
     * 播放器的判定（TouchInput.selectScrollAction / adjustBrightness）：
     *   起点 x 在「左 1/4」或「右 1/4」才认；水平位移 ≥ 垂直位移就变成拖动进度；
     *   亮度增量 = deltaY * 2 / 视频高度，所以一次 8% 屏高的滑动 ≈ 16% 亮度。
     * 只能走系统手势注入：播放器不暴露亮度会话命令，也不监听亮度按键。
     */
    public boolean brightnessSwipe(int dir) {
        if (instance == null || Build.VERSION.SDK_INT < 24) return false;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float w = dm.widthPixels, h = dm.heightPixels;
        float x = Math.max(48f, w * 0.18f);         // 左侧 18%：在「左侧 1/4」手势区内，又避开 24dp 边缘禁手势区
        float dy = Math.max(60f, h * 0.08f);        // 源码 deltaY*2/h → 8% 屏高 ≈ 每次 16% 亮度
        float cy = h / 2f;
        float y1 = dir > 0 ? cy + dy / 2f : cy - dy / 2f;
        float y2 = dir > 0 ? cy - dy / 2f : cy + dy / 2f;
        return swipe(x, y1, x, y2, 240);
    }

    private int scrollAction(int dir) {
        if (dir == 0) return AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        if (dir == 1) return AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
        // 左右滚动没有 ACTION_SCROLL_LEFT 常量，走 AccessibilityAction（API 23+）的 id
        if (Build.VERSION.SDK_INT >= 23) {
            return dir == 2
                    ? AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.getId()
                    : AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.getId();
        }
        return dir == 2 ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
    }

    /**
     * 收集节点。focusOnly=true 只收可聚焦/已聚焦节点（供焦点移动用）；
     * false 收全部可见节点（供找可滚动容器用）。
     */
    private void collect(AccessibilityNodeInfo n, ArrayList<AccessibilityNodeInfo> out,
                         int depth, boolean focusOnly) {
        if (n == null || depth > 40 || out.size() > 1500) return;
        try {
            if (n.isVisibleToUser() && (!focusOnly || n.isFocusable() || n.isFocused())) {
                out.add(n);
            }
        } catch (Throwable ignored) {
        }
        int cnt = 0;
        try {
            cnt = n.getChildCount();
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < cnt; i++) {
            AccessibilityNodeInfo c = null;
            try {
                c = n.getChild(i);
            } catch (Throwable ignored) {
            }
            if (c != null) collect(c, out, depth + 1, focusOnly);
        }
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
            suppressTakeover(1500L); // v120: 主动按 HOME 时别被桌面接管抢回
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
    /** v95: 追加文本（不整段替换）：在聚焦输入框当前内容后插入 text。 */
    public static boolean appendTextExact(String text) {
        HtAccessibility s = instance;
        if (s == null) return false;
        return s.setText(text == null ? "" : text, true);
    }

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
            // v87: 校验 SET_TEXT 真的写进去了（部分自定义输入框/WebView 会返回 true 但实际没变），
            // 未生效就返回 false，让上层回退到广播/输入法通道。
            if (ok) {
                try {
                    node.refresh();
                    CharSequence after = node.getText();
                    if (after == null || !value.contentEquals(after)) ok = false;
                } catch (Throwable ignored) {
                    ok = false;
                }
            }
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

    //------------------------------------------------------------------
    // 「搜索 / 全屏」等无 root 按键的无障碍替代能力
    //------------------------------------------------------------------

    /**
     * 按文案或 content-description 在当前窗口查找可点击节点并点击。
     * 用于无 root 下模拟「搜索」「全屏」这类没有全局 keyevent 的按钮：
     * 播放器/桌面上的搜索图标、全屏按钮通常带文字或 content-desc。
     * 返回命中的文案，未命中返回 null，便于上层给出明确提示。
     */
    public String clickByText(String... texts) {
        if (instance == null) return null;
        AccessibilityNodeInfo root;
        try { root = getRootInActiveWindow(); } catch (Throwable t) { return null; }
        if (root == null) return null;
        for (String t : texts) {
            AccessibilityNodeInfo node = null;
            try {
                java.util.List<AccessibilityNodeInfo> byText = root.findAccessibilityNodeInfosByText(t);
                if (byText != null && !byText.isEmpty()) node = byText.get(0);
            } catch (Throwable ignored) {}
            if (node == null) {
                node = findByContentDesc(root, t);
            }
            if (node != null) {
                boolean ok = clickNode(node);
                try { node.recycle(); } catch (Throwable ignored) {}
                if (ok) return t;
            }
        }
        return null;
    }

    /** 按 content-description 查找可点击节点（很多图标按钮只有 desc 没有 text）。 */
    private AccessibilityNodeInfo findByContentDesc(AccessibilityNodeInfo root, String desc) {
        if (root == null || desc == null) return null;
        ArrayList<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all, 0, false);
        String lower = desc.toLowerCase();
        for (int i = 0; i < all.size(); i++) {
            AccessibilityNodeInfo n = all.get(i);
            try {
                CharSequence cd = n.getContentDescription();
                if (cd != null && cd.toString().toLowerCase().contains(lower)
                        && (n.isClickable() || hasClickableParent(n))) {
                    return n;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    /**
     * 双击屏幕中心：多数播放器「双击画面 = 切换全屏 / 退出全屏」，
     * 是无 root 下最通用的全屏切换手段（不依赖界面文字/无障碍节点）。
     */
    public boolean doubleTapCenter() {
        if (Build.VERSION.SDK_INT < 24 || instance == null) return false;
        try {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            float cx = dm.widthPixels / 2f;
            float cy = dm.heightPixels / 2f;
            Path p = new Path();
            p.moveTo(cx, cy);
            GestureDescription.StrokeDescription first =
                    new GestureDescription.StrokeDescription(p, 0, 60);
            GestureDescription.StrokeDescription second =
                    new GestureDescription.StrokeDescription(p, 120, 60);
            GestureDescription desc = new GestureDescription.Builder()
                    .addStroke(first).addStroke(second).build();
            return dispatchGesture(desc, null, null);
        } catch (Throwable t) {
            L.w("双击全屏失败: " + t);
            return false;
        }
    }
}
