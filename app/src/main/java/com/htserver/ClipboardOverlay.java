package com.htserver;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * 用「临时悬浮窗」取得窗口焦点，从而读取系统剪贴板。
 *
 * 背景：Android 10 (API 29) 起，剪贴板读取只允许「前台且拥有窗口焦点」的应用。
 * 后台服务（Service context）读出来永远是空，日志会显示「读取受限」。
 *
 * 思路（Tasker 等工具的同类做法）：
 *   1. 临时添加一个 1×1、几乎全透明、不可触摸但**可获得焦点**的悬浮窗；
 *   2. 等窗口真正拿到焦点（View.hasWindowFocus()）；
 *   3. 此时本应用被视为前台，ClipboardManager 可以正常读到内容；
 *   4. 立即移除悬浮窗，把焦点还给电视当前界面。
 *
 * 代价：读数期间会短暂抢占窗口焦点（几十到几百毫秒），
 *      视频可能瞬间暂停；所以只在 Activity 不在前台时才用。
 *
 * 需要权限：SYSTEM_ALERT_WINDOW（设置里「显示在其他应用上层」/「悬浮窗」）。
 */
public final class ClipboardOverlay {

    /** 悬浮窗边长（1px 即可，只是用来拿焦点）。 */
    private static final int SIZE = 1;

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
     * 通过临时悬浮窗读取剪贴板。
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
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return null;

        View v = new View(ctx);
        // 给个极淡的背景，避免某些 ROM 认为窗口无内容而不布局
        v.setBackgroundColor(0x01000000);

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;

        // 关键：不能加 FLAG_NOT_FOCUSABLE —— 必须可获焦，系统才把本应用算作前台。
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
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

        boolean added = false;
        try {
            wm.addView(v, lp);
            added = true;

            long end = System.currentTimeMillis() + Math.max(100, waitMs);
            while (System.currentTimeMillis() < end && !v.hasWindowFocus()) {
                try { Thread.sleep(20); } catch (InterruptedException ignored) {}
            }
            boolean focused = v.hasWindowFocus();
            if (!focused) {
                // 某些电视/ROM 上 overlay 永远拿不到焦点，仍试读一次（有些版本只查 uid 前台）
                L.w("悬浮窗未取得窗口焦点，仍尝试读取剪贴板");
            }

            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                L.w("悬浮窗读剪贴板：系统剪贴板无内容");
                return null;
            }
            ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) return null;
            CharSequence cs = cd.getItemAt(0).coerceToText(ctx);
            if (cs == null || cs.length() == 0) return null;
            L.i("悬浮窗前台读剪贴板成功: " + cs.length() + " 字符（焦点=" + focused + "）");
            return cs.toString();
        } catch (Throwable t) {
            L.w("悬浮窗读剪贴板失败: " + t);
            return null;
        } finally {
            if (added) {
                try { wm.removeView(v); } catch (Throwable ignored) {}
            }
        }
    }
}
