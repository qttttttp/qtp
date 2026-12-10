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
import android.view.Display;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/**
 * MediaProjection 截屏（API 21+，无需 root）。
 *
 * 两种投影模式（Prefs.projectionMode）：
 *  0 = 会话保活（默认，稳定）：拿到授权后保持投影会话存活，反复复用同一个投影截图。
 *      适合 MIUI 等「token 一次性」机型——一旦 stop() 就再也用旧 token 重建不了，会像日志里
 *      那样「截一次成功、之后全失败」。代价：共享屏幕通知常驻（系统级，无法隐藏）。
 *  1 = 截完即停：每次截完 stop 投影，通知只闪一下；但 token 一次性机型每次截图前需重新授权。
 *      root 或已 appops allow 时授权框会自动通过，用户无感。
 *
 * 免授权弹窗：Tasker 用 `appops set <pkg> PROJECT_MEDIA allow`。有 root 时本类自动执行；
 * 无 root 时用户可在电脑执行一次：adb shell appops set com.htserver PROJECT_MEDIA allow。
 * root 设备走 screencap 引擎，完全不经过此类、无此通知。
 */
@TargetApi(21)
public final class CaptureManager {
    private static MediaProjection projection;
    private static int resultCode = 0;
    private static Intent resultData = null;
    private static HandlerThread thread;
    private static boolean stoppingBySelf = false; // 区分「自己 stop」与「系统 onStop」

    private CaptureManager() {}

    /**
     * 获取屏幕真实分辨率。
     *
     * 为什么不用 wm.getDefaultDisplay().getMetrics()：
     * 从 Service context 取 WindowManager 时，Android 11+ 对非 Activity context 的
     * display 查询有限制，拿到的可能不是物理分辨率；DisplayManager 的
     * getDisplay(DEFAULT_DISPLAY) + getRealMetrics() 在后台 Service 里更可靠。
     * 尺寸不对会让 VirtualDisplay 与屏幕不匹配，镜像出来的画面可能异常。
     */
    private static DisplayMetrics screenMetrics(Context ctx) {
        DisplayMetrics dm = new DisplayMetrics();
        try {
            DisplayManager dmgr = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dmgr == null ? null : dmgr.getDisplay(Display.DEFAULT_DISPLAY);
            if (d != null) {
                d.getRealMetrics(dm);
                if (dm.widthPixels > 0 && dm.heightPixels > 0 && dm.densityDpi > 0) return dm;
            }
        } catch (Throwable ignored) {}
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            wm.getDefaultDisplay().getRealMetrics(dm);
            if (dm.widthPixels > 0 && dm.heightPixels > 0 && dm.densityDpi > 0) return dm;
        } catch (Throwable ignored) {}
        DisplayMetrics res = ctx.getResources().getDisplayMetrics();
        if (dm.widthPixels <= 0 || dm.heightPixels <= 0) return res;
        return dm;
    }

    /**
     * 判断一帧是否「真的画好了」。
     *
     * 电视/盒子上 MediaProjection 创建 VirtualDisplay 后，系统会**先推一帧未合成的空帧**
     * （RGBA 四个通道全 0）。这种帧 PNG 压缩后只有几 KB，解码出来是全透明，
     * 客户端加载后就是一片纯黑——日志里「截到 9793 字节却全黑」正是这一帧。
     *
     * 判定方式：采样若干像素，四个字节全 0 视为空；只要出现任意非 0 字节，
     * 说明画面已经合成（纯黑界面 alpha 也是 255，不会被误杀）。
     */
    private static boolean hasVisiblePixels(ByteBuffer buf) {
        if (buf == null) return false;
        int cap = buf.capacity();
        if (cap < 8) return false;
        // 采样约 2048 个点，步长按 4 字节像素对齐
        int step = (cap / 2048) & ~3;
        if (step < 4) step = 4;
        int n = 0;
        for (int i = 0; i + 4 <= cap; i += step) {
            if (buf.get(i) != 0 || buf.get(i + 1) != 0
                    || buf.get(i + 2) != 0 || buf.get(i + 3) != 0) return true;
            if (++n >= 4096) break;
        }
        return false;
    }

    /** 由 MainActivity 按钮触发，弹出系统授权框（有 root 时先自动 appops 免弹窗）。 */
    public static void requestPermission(Activity activity, int requestCode) {
        if (Build.VERSION.SDK_INT < 21) return;
        grantProjectMediaByRoot(activity.getApplicationContext());
        MediaProjectionManager mpm = (MediaProjectionManager)
                activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        activity.startActivityForResult(mpm.createScreenCaptureIntent(), requestCode);
    }

    /**
     * 有 root 时用 Tasker 同款命令授予永久屏幕捕获权限，免去每次授权弹窗。
     * 无 root 时静默跳过——用户可在电脑执行一次 adb shell appops set com.htserver PROJECT_MEDIA allow。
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

    /** 由 MainActivity.onActivityResult 调用：保存令牌；若模式变化则清理旧投影。 */
    public static void onActivityResult(Context ctx, int code, Intent data) {
        if (code == 0 || data == null) {
            L.e("截屏授权被拒绝");
            forceStopProjection();
            resultCode = 0;
            resultData = null;
            clearSavedToken(ctx);
            return;
        }
        // 换了新令牌：必须停掉旧投影（旧 token 已废），否则新 token 建不出来
        if (resultData != null && !sameIntent(resultData, data)) forceStopProjection();
        resultCode = code;
        resultData = data;
        L.i("截屏授权成功（已保存令牌）");
        saveToken(ctx);
    }

    //------------------------------------------------------------------
    // 授权令牌持久化（Tasker 同款：只点一次，之后重启也能复用）
    //
    // resultData 里是 system_server 侧的 IMediaProjection binder 凭据，不是本进程对象，
    // 序列化保存后新进程反序列化仍指向同一系统对象，因此无需重新弹授权框。
    // 只有系统主动回收（锁屏/被抢占/撤销/Android 14 的复用限制）才失效，
    // 那时自动清掉并提示重新授权一次。
    //------------------------------------------------------------------
    private static void saveToken(Context ctx) {
        if (ctx == null || resultData == null || resultCode == 0) return;
        try {
            android.os.Parcel p = android.os.Parcel.obtain();
            resultData.writeToParcel(p, 0);
            byte[] bytes = p.marshall();
            p.recycle();
            String b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
            Prefs.setMpToken(ctx, resultCode, b64);
            L.i("截屏授权已持久化（下次启动免重新授权，令牌 " + bytes.length + " 字节）");
        } catch (Throwable t) {
            L.w("持久化截屏授权失败: " + t);
        }
    }

    private static boolean loadToken(Context ctx) {
        try {
            String b64 = Prefs.mpToken(ctx);
            int code = Prefs.mpTokenCode(ctx);
            if (b64 == null || b64.length() == 0 || code == 0) return false;
            byte[] bytes = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP);
            android.os.Parcel p = android.os.Parcel.obtain();
            p.unmarshall(bytes, 0, bytes.length);
            p.setDataPosition(0);
            Intent it = Intent.CREATOR.createFromParcel(p);
            p.recycle();
            if (it == null) return false;
            resultCode = code;
            resultData = it;
            return true;
        } catch (Throwable t) {
            L.w("读取持久化授权失败: " + t);
            return false;
        }
    }

    private static void clearSavedToken(Context ctx) {
        try { Prefs.clearMpToken(ctx); } catch (Throwable ignored) {}
    }

    private static boolean sameIntent(Intent a, Intent b) {
        if (a == null || b == null) return false;
        String sa = a.toURI();
        String sb = b.toURI();
        return sa != null && sa.equals(sb);
    }

    /** 是否持有可用的截屏授权令牌。 */
    public static boolean authorized() {
        return resultData != null && resultCode != 0;
    }

    /**
     * 诊断当前授权状态，用于日志/界面提示，区分「从未授权 / 进程重启丢失 / 已撤销」。
     * 令牌是进程内静态变量：服务被系统杀掉重启（START_STICKY）后必丢失，
     * 而系统投屏通知可能残留，导致「通知还在、却提示未授权」的困惑。
     */
    public static String authReason() {
        if (resultData != null && resultCode != 0) return "已授权";
        if (projection != null) return "投影在但令牌丢失（服务可能已重启，请重新点截屏授权）";
        return "未授权（请在本机 App 点「截屏授权」）";
    }

    /**
     * 彻底清除授权状态（令牌 + 投影 + 通知）。供界面「清除授权」或确认失效时调用，
     * 保证令牌与系统通知状态一致，避免「通知在=以为已授权」的误判。
     */
    public static void clearAuth(Context ctx) {
        forceStopProjection();
        resultCode = 0;
        resultData = null;
        clearSavedToken(ctx);
        L.i("已清除截屏授权状态（含通知与持久化令牌）");
    }

    /** 按需创建投影：会话保活模式下只创建一次，之后一直复用。 */
    /** 上一次 getMediaProjection 是否因「令牌彻底失效」失败（区别于系统未就绪等临时问题）。 */
    private static volatile boolean tokenInvalid = false;

    /** 注册投影回调。handler 必须显式给主线程 Looper，见下方说明。 */
    private static void attach(final MediaProjection mp) {
        // 关键：registerCallback 的 handler 不能传 null。
        // 传 null 时系统内部会 new Handler()（无参）→ 要求当前线程有 Looper。
        // 截图命令来自 HTTP 线程池线程（无 Looper），会抛
        // "Can't create handler inside thread ... that has not called Looper.prepare()"，
        // 导致无 root 设备每次截图都失败。这里显式用主线程 Looper 的 Handler。
        Handler cbHandler = new Handler(Looper.getMainLooper());
        mp.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                super.onStop();
                if (projection == mp) projection = null;
                if (!stoppingBySelf) {
                    L.w("系统已停止屏幕投影（锁屏/被抢占/撤销授权），下次截图需重新点「截屏授权」");
                }
            }
        }, cbHandler);
    }

    private static MediaProjection ensureProjection(Context ctx) {
        if (projection != null) return projection;
        if (resultData == null) return null;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager)
                    ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            final MediaProjection mp = mpm.getMediaProjection(resultCode, resultData);
            if (mp != null) {
                attach(mp);
                projection = mp;
                tokenInvalid = false;
                L.i("已创建屏幕投影（会话保活，通知常驻）");
            }
        } catch (SecurityException se) {
            // 令牌被系统回收，或 Android 14+ 限制同一 Intent 只能 getMediaProjection 一次
            tokenInvalid = true;
            projection = null;
            L.e("创建投影失败（令牌已失效）: " + se);
        } catch (Throwable t) {
            // 区分：这类是临时问题（系统服务未就绪等），令牌要保留，别误删
            projection = null;
            L.e("创建投影失败: " + t + "（保留令牌，稍后/重启再试）");
        }
        return projection;
    }

    /** 强制停掉投影并清空令牌引用（换授权/拒绝时用）。 */
    private static void forceStopProjection() {
        if (projection != null) {
            stoppingBySelf = true;
            try { projection.stop(); } catch (Throwable ignored) {}
            projection = null;
            stoppingBySelf = false;
            L.i("已停止屏幕投影");
        }
    }

    /** 截完即停模式：只停投影让通知消失（下次截图需重新授权）。 */
    private static void stopAfterCapture(Context ctx) {
        if (Prefs.projectionMode(ctx) != 1) return; // 默认保活模式不动
        // 停投影但保留令牌：appops allow / root 下重新授权会自动通过
        stoppingBySelf = true;
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) {}
        projection = null;
        stoppingBySelf = false;
        L.i("截完即停：共享屏幕通知已消失（下次截图将尝试重新授权）");
        // 令牌一次性机型：清空旧令牌，强制下次走新授权
        resultData = null;
        resultCode = 0;
        clearSavedToken(ctx);
    }

    /** 界面切换投影模式时调用：切到保活可复用现有投影；切到即停则先停掉。 */
    public static void onModeChanged(Context ctx) {
        if (Prefs.projectionMode(ctx) == 1) {
            stopAfterCapture(ctx);
        }
    }

    /**
     * 截屏并保存到 outFile。返回是否成功。
     */
    public static synchronized boolean capture(Context ctx, File outFile) {
        if (Build.VERSION.SDK_INT < 21) return false;
        MediaProjection mp = ensureProjection(ctx);
        if (mp == null) return false;
        ImageReader reader = null;
        VirtualDisplay vd = null;
        try {
            DisplayMetrics dm = screenMetrics(ctx);
            int w = dm.widthPixels;
            int h = dm.heightPixels;
            int dpi = dm.densityDpi;

            if (thread == null) {
                thread = new HandlerThread("capture");
                thread.start();
            }
            Handler handler = new Handler(thread.getLooper());
            reader = ImageReader.newInstance(w, h,
                    android.graphics.PixelFormat.RGBA_8888, 2);
            final Object lock = new Object();
            final boolean[] done = {false};
            final long startMs = System.currentTimeMillis();
            final int[] emptyFrames = {0};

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
                        // 【关键】丢弃 VirtualDisplay 刚建立时推来的「未合成空帧」。
                        // 这种帧 RGBA 全 0，压缩后仅几 KB，解码即全透明 → 客户端看到纯黑。
                        // 1.5s 内的空帧一律跳过，等系统真正合成出画面；超过 1.5s 仍空
                        // 才接受（说明画面本身就是黑的，不能无限等待）。
                        if (!hasVisiblePixels(buf)) {
                            long el = System.currentTimeMillis() - startMs;
                            if (el < 1500) {
                                emptyFrames[0]++;
                                if (emptyFrames[0] <= 3) {
                                    L.w("丢弃空帧(第 " + emptyFrames[0] + " 帧，" + el + "ms)，等待画面合成…");
                                }
                                return;
                            }
                            L.w("等待 " + el + "ms 仍无画面内容，按真实黑屏处理");
                        }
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

            vd = mp.createVirtualDisplay("ht-capture", w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, handler);

            synchronized (lock) {
                long end = System.currentTimeMillis() + 8000;  // 首帧合成可能要几秒
                int refresh = 0;
                while (!done[0] && System.currentTimeMillis() < end) {
                    lock.wait(300);
                    if (done[0]) break;
                    // 静止画面（电视桌面不动）时，系统可能只在创建投影时推一次空帧、
                    // 之后不再回调，光等永远等不到。重挂一次 Surface 会强制它重新
                    // 合成并推帧，能把这类"卡在空帧"的情况救回来（最多重试 2 次）。
                    long el = System.currentTimeMillis() - startMs;
                    if (vd != null && refresh < 2 && el > 1200L * (refresh + 1)) {
                        try {
                            vd.setSurface(null);
                            vd.setSurface(reader.getSurface());
                            refresh++;
                            L.w("等待首帧超时(" + el + "ms)，重挂 Surface 触发重新合成（第 " + refresh + " 次）");
                        } catch (Throwable t) {
                            refresh = 2;
                        }
                    }
                }
            }
            boolean ok = outFile.exists() && outFile.length() > 64;
            stopAfterCapture(ctx);
            return ok;
        } catch (Throwable t) {
            L.e("截屏失败: " + t);
            return false;
        } finally {
            // 关键：任何异常路径都要释放 VirtualDisplay / ImageReader，
            // 否则连续截图失败会堆积 GraphicBuffer 导致进程 OOM 闪退。
            if (vd != null) { try { vd.release(); } catch (Throwable ignored) {} }
            if (reader != null) { try { reader.close(); } catch (Throwable ignored) {} }
        }
    }

    /**
     * 纯内存截屏：返回 PNG 字节，不落盘。供内存直传端点使用。
     * 逻辑与 capture() 相同，只是把 Bitmap.compress 输出到 ByteArrayOutputStream。
     * 失败返回 null。
     */
    public static byte[] captureBytes(Context ctx) {
        return captureBytes(ctx, 0);
    }

    /** jpegQuality>0 时压缩为 JPEG（高频预览），=0 为 PNG（取点定帧）。 */
    public static synchronized byte[] captureBytes(Context ctx, int jpegQuality) {
        if (Build.VERSION.SDK_INT < 21) return null;
        MediaProjection mp = ensureProjection(ctx);
        if (mp == null) return null;
        ImageReader reader = null;
        VirtualDisplay vd = null;
        try {
            DisplayMetrics dm = screenMetrics(ctx);
            int w = dm.widthPixels;
            int h = dm.heightPixels;
            int dpi = dm.densityDpi;

            if (thread == null) {
                thread = new HandlerThread("capture-mem");
                thread.start();
            }
            Handler handler = new Handler(thread.getLooper());
            reader = ImageReader.newInstance(w, h,
                    android.graphics.PixelFormat.RGBA_8888, 2);
            final Object lock = new Object();
            final boolean[] done = {false};
            final byte[][] result = {null};
            final long startMs = System.currentTimeMillis();
            final int[] emptyFrames = {0};

            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader ir) {
                    Image img = null;
                    try {
                        img = ir.acquireLatestImage();
                        if (img == null) return;
                        Image.Plane[] planes = img.getPlanes();
                        ByteBuffer buf = planes[0].getBuffer();
                        int pixelStride = planes[0].getPixelStride();
                        int rowStride = planes[0].getRowStride();
                        // 同 capture()：丢弃 VirtualDisplay 建成瞬间的未合成空帧（RGBA 全 0）。
                        if (!hasVisiblePixels(buf)) {
                            long el = System.currentTimeMillis() - startMs;
                            if (el < 1500) {
                                emptyFrames[0]++;
                                if (emptyFrames[0] <= 3) {
                                    L.w("内存截图丢弃空帧(第 " + emptyFrames[0] + " 帧，" + el + "ms)，等待画面合成…");
                                }
                                return;
                            }
                            L.w("内存截图等待 " + el + "ms 仍无画面内容，按真实黑屏处理");
                        }
                        int rowPadding = rowStride - pixelStride * w;
                        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                                w + rowPadding / pixelStride, h,
                                android.graphics.Bitmap.Config.ARGB_8888);
                        bmp.copyPixelsFromBuffer(buf);
                        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(
                                bmp, 0, 0, w, h);
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        if (jpegQuality > 0) {
                            out.compress(android.graphics.Bitmap.CompressFormat.JPEG, jpegQuality, bos);
                        } else {
                            out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos);
                        }
                        result[0] = bos.toByteArray();
                        out.recycle();
                        bmp.recycle();
                        done[0] = true;
                        synchronized (lock) { lock.notifyAll(); }
                    } catch (Throwable t) {
                        L.e("内存截屏失败: " + t);
                        done[0] = true;
                        synchronized (lock) { lock.notifyAll(); }
                    } finally {
                        if (img != null) img.close();
                    }
                }
            }, handler);

            vd = mp.createVirtualDisplay("ht-capture-mem", w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, handler);

            synchronized (lock) {
                long end = System.currentTimeMillis() + 8000;  // TV 合成慢，5s→8s
                int refresh = 0;
                while (!done[0] && System.currentTimeMillis() < end) {
                    lock.wait(300);
                    if (done[0]) break;
                    // 同 capture()：静止画面只推一次空帧时，重挂 Surface 强制重新合成。
                    long el = System.currentTimeMillis() - startMs;
                    if (vd != null && refresh < 2 && el > 1200L * (refresh + 1)) {
                        try {
                            vd.setSurface(null);
                            vd.setSurface(reader.getSurface());
                            refresh++;
                            L.w("内存截图等待首帧超时(" + el + "ms)，重挂 Surface 触发重新合成（第 " + refresh + " 次）");
                        } catch (Throwable t) {
                            refresh = 2;
                        }
                    }
                }
            }
            boolean got = result[0] != null && result[0].length > 64;
            stopAfterCapture(ctx);
            if (!got) L.w("captureBytes 未拿到图像帧（投影可能被系统停止或合成超时）");
            return got ? result[0] : null;
        } catch (Throwable t) {
            L.e("内存截屏异常: " + t);
            return null;
        } finally {
            // 任何异常路径都释放，避免连续失败堆积 GraphicBuffer → OOM 闪退。
            if (vd != null) { try { vd.release(); } catch (Throwable ignored) {} }
            if (reader != null) { try { reader.close(); } catch (Throwable ignored) {} }
        }
    }

    /**
     * 带自愈重试的落盘截图（供 ~截屏~ 取文件命令用）。逻辑同 captureBytesWithRetry。
     */
    public static boolean captureWithRetry(Context ctx, File outFile) {
        boolean ok = capture(ctx, outFile);
        if (ok) return true;
        L.w("落盘截图第一次失败，清掉旧投影后重建重试…");
        forceStopProjection();
        ok = capture(ctx, outFile);
        if (!ok) {
            forceStopProjection();
            // 不再清空令牌：清令牌会让界面显示「✗点授权」，制造反复授权的假象。
            // MediaProjection 取不到帧是引擎问题，不是授权问题，重新授权也无用。
            L.e("落盘截图重试仍失败：MediaProjection 在此设备取不到帧，请确认截图引擎已优先走 screencap");
        }
        return ok;
    }

    /**
     * 带自愈重试的内存截图（供 /shot 等关键命令用）。
     *
     * 电视盒子上 MediaProjection 的高发问题：投影被系统停掉/令牌一次性失效后，
     * 静态 projection 引用还指向已死对象，ensureProjection 直接复用 → 每次截图都拿不到帧。
     * 这里第一次失败就强制清掉旧投影引用、重建一次再试，能自愈"截一次成功后全失败"。
     */
    public static byte[] captureBytesWithRetry(Context ctx, int jpegQuality) {
        byte[] r = captureBytes(ctx, jpegQuality);
        if (r != null && r.length > 64) return r;
        // 第一次失败：很可能是死投影/失效令牌 → 清掉重建，再试一次
        L.w("内存截图第一次失败，清掉旧投影后重建重试…");
        forceStopProjection();
        r = captureBytes(ctx, jpegQuality);
        if (r != null && r.length > 64) {
            L.i("内存截图重试成功（自愈）: " + r.length + " 字节");
        } else {
            // 再失败：只停投影，不清令牌。清令牌会让界面显示「✗点授权」误导用户反复授权，
            // 但真正的问题是 MediaProjection 在此电视取不到帧，重新授权也解决不了。
            forceStopProjection();
            L.e("内存截图重试仍失败：MediaProjection 取不到帧（非授权问题），应由 screencap 通道兜底");
        }
        return r;
    }

    /** 兼容旧调用：投影改为按需创建，此处不再主动建；仅打印授权状态诊断。 */
    public static void restore(Context ctx) {
        // 令牌持久化（Tasker 同款）：进程重启后先从本地恢复，能复用就不必再点授权。
        if (!authorized()) {
            if (loadToken(ctx)) {
                L.i("发现已保存的截屏授权，尝试重建投影…");
                MediaProjection mp = ensureProjection(ctx);
                if (mp != null) {
                    L.i("截屏授权恢复成功（本次启动无需重新点授权）");
                } else if (tokenInvalid) {
                    L.w("保存的授权已失效（系统已回收或系统版本复用限制），需重新点一次「截屏授权」");
                    clearSavedToken(ctx);
                    resultCode = 0;
                    resultData = null;
                    tokenInvalid = false;
                } else {
                    // 系统服务可能尚未就绪（开机自启场景），保留令牌，等首次截图时再试
                    L.w("暂时无法建立投影（系统可能未就绪），已保留授权，首次截图时重试");
                }
            }
        }
        L.i("截屏授权状态（服务启动）: " + authReason());
    }
}
