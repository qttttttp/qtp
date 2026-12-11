package com.htserver;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

/**
 * 全局系统亮度通道。
 *
 * OK影视 的 TouchInput.adjustBrightness() 改的是「自己窗口」的
 * WindowManager.LayoutParams.screenBrightness，但 Android 的 DisplayPowerController
 * 会把当前可见窗口的 brightness override 作用到整块屏幕，所以看起来像改了系统亮度。
 * 跨进程没法改别人窗口的 LayoutParams；ht服务端 要做到同样的效果有两条路：
 *
 *   1) 用「修改系统设置」权限（WRITE_SETTINGS）写 Settings.System.SCREEN_BRIGHTNESS——全局生效，
 *      与当前在前台的是哪个 App 无关，也不需要手势、不需要播放器在前台；
 *   2) 有 root 时用 settings put system 命令，效果同上。
 *
 * 播放器自己的那条手势路径保留在 HtAccessibility.brightnessSwipe()，两者互不冲突：
 * 系统亮度是底，播放器窗口 override 是盖在上面的临时层。
 */
public final class SystemBrightness {

    private SystemBrightness() {}

    /** 当前系统亮度（0-100）。 */
    public static String get(Context ctx) {
        try {
            float v = Settings.System.getFloat(ctx.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, 128f);
            int pct = Math.round(v / 255f * 100f);
            int mode = Settings.System.getInt(ctx.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
            return "OK(系统亮度 " + pct + "%" + (mode == 1 ? " · 自动亮度" : "") + ")";
        } catch (Throwable t) {
            return "ERR: 读取系统亮度失败 " + t;
        }
    }

    /**
     * 设置系统亮度（0-100）。优先用 WRITE_SETTINGS；没有就退回 root shell。
     * 先关自动亮度，否则很多机型会立刻把写入值覆盖掉。
     */
    public static String set(Context ctx, int pct) {
        int value = Math.max(0, Math.min(100, pct));
        int raw = Math.round(value * 255f / 100f);
        try {
            if (Build.VERSION.SDK_INT >= 23 && Settings.System.canWrite(ctx)) {
                Settings.System.putInt(ctx.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
                Settings.System.putInt(ctx.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS, raw);
                return "OK(系统亮度 " + value + "% → " + raw + "/255)";
            }
        } catch (Throwable t) {
            L.w("系统亮度写入失败: " + t);
        }
        // 无 WRITE_SETTINGS 时尝试 root
        String out = Shell.exec("settings put system screen_brightness_mode 0; settings put system screen_brightness " + raw, 5000);
        String low = out == null ? "" : out.toLowerCase(java.util.Locale.US);
        if (low.contains("permission denied") || low.contains("not permitted")
                || low.contains("not allowed") || low.contains("securityexception")
                || low.contains("error") || low.startsWith("[")) {
            return "ERR: 需要「修改系统设置」权限或 root。电视上打开 ht服务端 →「权限/自启动」→「修改系统设置」"
                    + "，再重试。当前返回：" + out.trim();
        }
        return "OK(系统亮度 " + value + "% → " + raw + "/255" + (out.trim().isEmpty() ? "" : " · " + out.trim()) + ")";
    }

    /**
     * 命令参数：空/get=查询；60=设为 60%；+10/-10=在当前值上增减。
     */
    public static String command(Context ctx, String arg) {
        String a = arg == null ? "" : arg.trim();
        try {
            if (a.length() == 0 || a.equalsIgnoreCase("get") || a.equalsIgnoreCase("?")) return get(ctx);
            if (a.startsWith("+") || a.startsWith("-")) {
                int delta = Integer.parseInt(a);
                float v = Settings.System.getFloat(ctx.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS, 128f);
                int cur = Math.round(v / 255f * 100f);
                return set(ctx, cur + delta);
            }
            return set(ctx, Integer.parseInt(a));
        } catch (NumberFormatException e) {
            return "ERR: 亮度参数应为 0-100、+N 或 -N（如 60、+10）";
        } catch (Throwable t) {
            return "ERR: 系统亮度失败 " + t;
        }
    }
}
