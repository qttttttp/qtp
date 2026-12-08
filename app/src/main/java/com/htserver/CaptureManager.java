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
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/**
 * MediaProjection 截屏（API 21+，无需 root）。
 * 需先由 Activity 调用 requestPermission() 获得一次用户授权，
 * 之后即可把屏幕内容存成 PNG 供 8888 端口拉取。
 */
@TargetApi(21)
public final class CaptureManager {
    private static MediaProjection projection;
    private static int resultCode = 0;
    private static Intent resultData = null;
    private static HandlerThread thread;

    private CaptureManager() {}

    /** 由 MainActivity 按钮触发，弹出系统授权框。 */
    public static void requestPermission(Activity activity, int requestCode) {
        if (Build.VERSION.SDK_INT < 21) return;
        MediaProjectionManager mpm = (MediaProjectionManager)
                activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        activity.startActivityForResult(mpm.createScreenCaptureIntent(), requestCode);
    }

    /** 由 MainActivity.onActivityResult 调用，保存授权结果。 */
    public static void onActivityResult(Context ctx, int code, Intent data) {
        if (code == 0 || data == null) {
            L.e("截屏授权被拒绝");
            projection = null;
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager)
                ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        try {
            projection = mpm.getMediaProjection(code, data);
            resultCode = code;
            resultData = data;
            L.i("截屏授权成功（MediaProjection）");
        } catch (Throwable t) {
            projection = null;
            L.e("截屏授权失败: " + t);
        }
    }

    public static boolean authorized() {
        return projection != null;
    }

    /**
     * 截屏并保存到 outFile。无 root 但已授权时可用。
     * 返回是否成功。
     */
    public static boolean capture(Context ctx, File outFile) {
        if (Build.VERSION.SDK_INT < 21) return false;
        MediaProjection mp = projection;
        if (mp == null) {
            // 尝试用已保存的 result 重建（某些系统 projection 会被回收）
            try {
                MediaProjectionManager mpm = (MediaProjectionManager)
                        ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                if (resultData != null) projection = mp = mpm.getMediaProjection(resultCode, resultData);
            } catch (Throwable t) {
                return false;
            }
            if (mp == null) return false;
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
            return outFile.exists() && outFile.length() > 64;
        } catch (Throwable t) {
            L.e("截屏失败: " + t);
            return false;
        }
    }

    /** 从 Activity 拿到结果后重建投影（服务被杀后恢复用）。 */
    public static void restore(Context ctx) {
        if (projection == null && resultData != null) onActivityResult(ctx, resultCode, resultData);
    }
}
