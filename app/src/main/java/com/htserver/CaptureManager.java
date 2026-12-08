package com.htserver;

import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/**
 * MediaProjection 截屏（API 21+，无需 root）。
 * 需先由 Activity 调用 requestPermission() 获得一次用户授权。
 *
 * 关于「正在共享屏幕」通知：这是 Android 的系统级安全提示，只要投影会话存活就会显示，
 * 应用层无法把它彻底隐藏。但和 Tasker 一样，可以「截完立即 stop 投影」，让通知只闪现
 * 1~2 秒就消失——这是最贴近 Tasker 效果的做法。root 设备走 screencap 引擎，完全无此通知。
 *
 * 授权弹窗方面：Tasker 用 `appops set <pkg> PROJECT_MEDIA allow` 免每次弹窗。
 * 有 root 时本类也用同样命令自动授予（见 grantProjectMediaByRoot）；
 * 无 root 时需在电脑上执行一次：adb shell appops set com.htserver PROJECT_MEDIA allow
 */
@TargetApi(21)
public final class CaptureManager {
    // 空闲 5 秒后释放投影：连续截图复用同一会话，停手后通知自动消失。
    // 不设为 0 是因为 Android 14+ 的授权 token 一次性，stop 后同一 token 无法重建。
    private static final long IDLE_RELEASE_MS = 5000;

    private static MediaProjection projection;
    private static int resultCode = 0;
    private static Intent resultData = null;
    private static HandlerThread thread;
    private static Handler releaseHandler;
    private static final Runnable releaseTask = new Runnable() {
        public void run() { releaseProjection(); }
    };

    private CaptureManager() {}

    /** 由 MainActivity 按钮触发，弹出系统授权框。 */
    public static void requestPermission(Activity activity, int requestCode) {
        if (Build.VERSION.SDK_INT < 21) return;
        // 有 root 时先按 Tasker 的方式免掉后续授权弹窗（appops PROJECT_MEDIA allow）
        grantProjectMediaByRoot(activity.getApplicationContext());
        MediaProjectionManager mpm = (MediaProjectionManager)
                activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        activity.startActivityForResult(mpm.createScreenCaptureIntent(), requestCode);
    }

    /**
     * 有 root 时用 Tasker 同款命令授予永久屏幕捕获权限，免去每次授权弹窗：
     * appops set <pkg> PROJECT_MEDIA allow（Android 14+ 再写一次 settings 持久化）。
     * 无 root 时静默跳过——用户可在电脑执行 adb shell appops set com.htserver PROJECT_MEDIA allow。
     */
    public static void grantProjectMediaByRoot(Context ctx) {
        try {
            if (!Shell.hasRoot()) return;
            String pkg = ctx.getPackageName();
            Shell.exec("appops set " + pkg + " PROJECT_MEDIA allow", 4000);
            if (Build.VERSION.SDK_INT >= 23) {
                Shell.exec("appops set --uid " + pkg + " PROJECT_MEDIA allow", 4000);
            }
            L.i("已用 root 授予 PROJECT_MEDIA（免截屏授权弹窗）");
        } catch (Throwable t) {
            L.w("授予 PROJECT_MEDIA 失败: " + t);
        }
    }

    /** 由 MainActivity.onActivityResult 调用：只保存授权令牌，不立即建投影。 */
    public static void onActivityResult(Context ctx, int code, Intent data) {
        if (code == 0 || data == null) {
            L.e("截屏授权被拒绝");
            releaseProjection();
            resultCode = 0;
            resultData = null;
            return;
        }
        resultCode = code;
        resultData = data;
        L.i("截屏授权成功（已保存令牌，投影按需创建，空闲自动释放）");
    }

    /** 是否持有可用的截屏授权令牌（注意：不代表投影当前存活）。 */
    public static boolean authorized() {
        return resultData != null && resultCode != 0;
    }

    /** 按需创建投影，仅在真正截图时调用。 */
    private static MediaProjection ensureProjection(Context ctx) {
        if (projection != null) return projection;
        if (resultData == null) return null;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager)
                    ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            final MediaProjection mp = mpm.getMediaProjection(resultCode, resultData);
            if (mp != null) {
                // 监听系统停止投影（锁屏/用户撤销/其他录屏抢占），及时清理并提示重新授权
                if (Build.VERSION.SDK_INT >= 21) {
                    mp.registerCallback(new MediaProjection.Callback() {
                        @Override
                        public void onStop() {
                            super.onStop();
                            if (projection == mp) projection = null;
                            L.w("系统已停止屏幕投影，下次截图需重新点「截屏授权」");
                        }
                    }, null);
                }
                projection = mp;
                L.i("已临时创建屏幕投影（共享通知将短暂出现）");
            }
        } catch (Throwable t) {
            L.e("创建投影失败: " + t + "（如反复失败请重新点「截屏授权」）");
            projection = null;
        }
        return projection;
    }

    /** 释放投影，系统「正在共享屏幕」通知随之消失。 */
    private static void releaseProjection() {
        if (projection != null) {
            try { projection.stop(); } catch (Throwable ignored) {}
            projection = null;
            L.i("已释放屏幕投影（共享通知应已消失）");
        }
    }

    /** 截图后安排空闲释放；连续截图会不断顺延，停下 IDLE_RELEASE_MS 后才释放。 */
    private static void scheduleIdleRelease() {
        if (releaseHandler == null) releaseHandler = new Handler(Looper.getMainLooper());
        releaseHandler.removeCallbacks(releaseTask);
        releaseHandler.postDelayed(releaseTask, IDLE_RELEASE_MS);
    }

    /**
     * 截屏并保存到 outFile。无 root 但已授权时可用。
     * 返回是否成功。截完不立即 stop，交给空闲计时器释放，兼顾连续截图。
     */
    public static boolean capture(Context ctx, File outFile) {
        if (Build.VERSION.SDK_INT < 21) return false;
        MediaProjection mp = ensureProjection(ctx);
        if (mp == null) {
            scheduleIdleRelease();
            return false;
        }
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getMetrics(dm);
            int w = dm.widthPixels;
            int h = dm.heightPixels;
            int dpi = dm.densityDpi;

            if (thread == null) {
                thread = new HandlerThread("capture");
                thread.start();
            }
            Handler handler = new Handler(thread.getLooper());
            ImageReader reader = ImageReader.newInstance(w, h,
                    android.graphics.PixelFormat.RGBA_8888, 2);
            final Object lock = new Object();
            final boolean[] done = {false};

            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader ir) {
                    Image img = null;
                    FileOutputStream fos = null;
                    try {
                        img = ir.acquireLatestImage();
                        if (img == null) return;
                        Image.Plane[] planes = img.getPlanes();
                        ByteBuffer buf = planes[0].getBuffer();
                        int pixelStride = planes[0].getPixelStride();
                        int rowStride = planes[0].getRowStride();
                        int rowPadding = rowStride - pixelStride * w;
                        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                                w + rowPadding / pixelStride, h,
                                android.graphics.Bitmap.Config.ARGB_8888);
                        bmp.copyPixelsFromBuffer(buf);
                        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(
                                bmp, 0, 0, w, h);
                        fos = new FileOutputStream(outFile);
                        out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos);
                        fos.flush();
                        L.i("截图成功（MediaProjection）: " + outFile.getName());
                        out.recycle();
                        bmp.recycle();
                        done[0] = true;
                        synchronized (lock) { lock.notifyAll(); }
                    } catch (Throwable t) {
                        L.e("截屏保存失败: " + t);
                        done[0] = true;
                        synchronized (lock) { lock.notifyAll(); }
                    } finally {
                        if (img != null) img.close();
                        if (fos != null) {
                            try { fos.close(); } catch (Exception ignored) {}
                        }
                    }
                }
            }, handler);

            VirtualDisplay vd = mp.createVirtualDisplay("ht-capture", w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, handler);

            synchronized (lock) {
                long end = System.currentTimeMillis() + 5000;
                while (!done[0] && System.currentTimeMillis() < end) {
                    lock.wait(300);
                }
            }
            vd.release();
            reader.close();
            boolean ok = outFile.exists() && outFile.length() > 64;
            scheduleIdleRelease();
            return ok;
        } catch (Throwable t) {
            L.e("截屏失败: " + t);
            scheduleIdleRelease();
            return false;
        }
    }

    /**
     * 兼容旧调用：授权令牌保存在内存里，不再主动创建投影（避免通知常驻）。
     * 进程重启后令牌丢失，需用户重新点「截屏授权」。
     */
    public static void restore(Context ctx) {
        // no-op：投影改为按需创建
    }
}
