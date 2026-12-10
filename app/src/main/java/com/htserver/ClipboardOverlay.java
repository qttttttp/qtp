package com.htserver;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 用「临时悬浮窗」取得窗口焦点，从而读取系统剪贴板。
 *
 * 背景：Android 10 (API 29) 起，剪贴板读取只允许「前台且拥有窗口焦点」的应用。
 * 后台服务（Service context）读出来永远是空，日志会显示「读取受限」。
 *
 * 思路（Tasker 等工具的同类做法）：
 *   1. 临时添加一个 1×1、几乎全透明、不可触摸但**可获得焦点**的悬浮窗；
 *   2. 等窗口真正拿到焦点（View.hasWindowFocus()）；
 *   3. 此时本应用被视为前台，ClipboardManager 可以正常读取；
 *   4. 立即移除悬浮窗，把焦点还给电视当前界面。
 *
 * 【关键实现约束】所有窗口操作必须在**有 Looper 的线程**（主线程）执行：
 *   WindowManager.addView() 内部会创建 ViewRootImpl，它要求当前线程有 Looper。
 *   而收剪贴命令来自 HTTP 线程池线程（pool-N-thread-M，没有 Looper），
 *   直接在那里 addView 会抛
 *   "Can't create handler inside thread ... that has not called Looper.prepare()"。
 *   所以这里把整段 UI 操作 post 到主线程，调用线程只阻塞等待结果。
 *
 * 代价：读数期间会短暂抢占窗口焦点（几十到几百毫秒），视频可能瞬间暂停；
 *      所以只在 Activity 不在前台时才用。
 *
 * 需要权限：SYSTEM_ALERT_WINDOW（设置里「显示在其他应用上层」/「悬浮窗」）。
 */
public final class ClipboardOverlay {

    /** 悬浮窗边长（1px 即可，只是用来拿焦点）。 */
    private static final int SIZE = 1;

    /** 拿到焦点后若第一次读为空，再补试的次数（部分 ROM 前台状态更新稍滞后）。 */
    private static final int READ_RETRY = 2;

    private ClipboardOverlay() {}

    /** 是否已授予悬浮窗权限。 */
    public static boolean canUse(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            return Settings.canDrawOverlays(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 通过临时悬浮窗读取剪贴板（可在任意线程调用）。
     *
     * @param waitMs 等待窗口获得焦点的最长毫秒（一般 100~400ms 足够）
     * @return 剪贴板文字；拿不到/无权限/为空返回 null
     */
    public static String read(Context ctx, int waitMs) {
        if (ctx == null) return null;
        if (!canUse(ctx)) {
            L.w("悬浮窗读剪贴板：未授予「显示在其他应用上层」权限，跳过");
            return null;
        }
        final WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return null;

        // 本方法靠 CountDownLatch 阻塞等待主线程完成，绝不能从主线程调用（会 ANR）。
        if (Looper.myLooper() == Looper.getMainLooper()) {
            L.w("悬浮窗读剪贴板不能在主线程调用（会阻塞 UI），已跳过");
            return null;
        }

        final int wait = Math.max(120, waitMs);
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] result = {null};

        // 全部窗口操作交给主线程（addView 需要 Looper），调用线程只等待。
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                View v;
                WindowManager.LayoutParams lp;
                try {
                    v = new View(ctx);
                    // 给个极淡的背景，避免某些 ROM 认为窗口无内容而不布局
                    v.setBackgroundColor(0x01000000);

                    int type = Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;

                    // 关键：不能加 FLAG_NOT_FOCUSABLE —— 必须可获焦，系统才把本应用算作前台。
                    lp = new WindowManager.LayoutParams(
                            SIZE, SIZE, type,
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                            PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP | Gravity.START;
                    lp.x = 0;
                    lp.y = 0;
                    lp.alpha = 0.01f;
                    if (Build.VERSION.SDK_INT >= 30) {
                        try { lp.setTitle("ht-clip"); } catch (Throwable ignored) {}
                    }
                } catch (Throwable t) {
                    L.w("悬浮窗参数构造失败: " + t);
                    latch.countDown();
                    return;
                }

                try {
                    wm.addView(v, lp);
                } catch (Throwable t) {
                    L.w("悬浮窗添加失败: " + t);
                    latch.countDown();
                    return;
                }
                L.i("悬浮窗已添加，等待获取窗口焦点（最多 " + wait + "ms）…");
                poll(wm, v, ctx, System.currentTimeMillis() + wait, latch, result, 0);
            }
        });

        try {
            if (!latch.await(wait + 2000L, TimeUnit.MILLISECONDS)) {
                L.w("悬浮窗读剪贴板超时（" + (wait + 2000) + "ms 未完成）");
            }
        } catch (InterruptedException ignored) {
        }
        return result[0];
    }

    /**
     * 在主线程轮询窗口焦点（用 postDelayed 递归，绝不阻塞主线程）。
     * 拿到焦点后读取剪贴板；为空且还有重试次数则稍后再试一次。
     */
    private static void poll(final WindowManager wm, final View v, final Context ctx,
                             final long end, final CountDownLatch latch,
                             final String[] out, final int tries) {
        boolean focused = false;
        try {
            focused = v.hasWindowFocus();
        } catch (Throwable ignored) {
        }

        if (!focused && System.currentTimeMillis() < end) {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    poll(wm, v, ctx, end, latch, out, tries);
                }
            }, 25);
            return;
        }

        String text = null;
        try {
            if (!focused) {
                // 某些电视/ROM 上 overlay 永远拿不到焦点，仍试读一次（有些版本只查 uid 前台）
                L.w("悬浮窗未取得窗口焦点，仍尝试读取剪贴板");
            }
            text = readClipNow(ctx, focused);
        } finally {
            if (text == null && focused && tries < READ_RETRY) {
                // 焦点有了但读为空：前台状态可能刚生效，稍等再试，先不移除窗口
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        poll(wm, v, ctx, System.currentTimeMillis() + 200, latch, out, tries + 1);
                    }
                }, 100);
                return;
            }
            try { wm.removeView(v); } catch (Throwable ignored) {}
            out[0] = text;
            latch.countDown();
        }
    }

    private static String readClipNow(Context ctx, boolean focused) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                L.w("悬浮窗读剪贴板：系统剪贴板无内容（hasPrimaryClip=false）");
                return null;
            }
            ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) return null;
            CharSequence cs = cd.getItemAt(0).coerceToText(ctx);
            if (cs == null || cs.length() == 0) return null;
            L.i("悬浮窗前台读剪贴板成功: " + cs.length() + " 字符（焦点=" + focused + "）");
            return cs.toString();
        } catch (Throwable t) {
            L.w("悬浮窗读剪贴板异常: " + t);
            return null;
        }
    }
}
