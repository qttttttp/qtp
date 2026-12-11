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
 * 投影策略：固定「会话保活」，不再提供「截完即停」。
 * 拿到一次授权后保持投影会话存活，反复复用同一个投影截图——MIUI / 华为等「token 一次性」机型
 * 一旦 stop() 就再也用旧 token 重建不了，表现为「截一次成功、之后全失败」。
 * 代价是共享屏幕通知常驻（系统级，无法隐藏）；换来的是一劳永逸，用户不必每次截图重新授权。
 * 授权在 App 打开时自动弹出一次（见 MainActivity.autoAskCapture）。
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
    public static void requestPermission(final Activity activity, int requestCode) {
        if (Build.VERSION.SDK_INT < 21) return;
        // root 下先 appops 免弹窗，但 Shell.hasRoot()/exec 可能阻塞数秒（无 root 时 su 探测要等超时），
        // 放后台执行，主线程立刻弹授权框——否则自动申请会把主线程卡住，触发系统 App Freeze。
        final Context app = activity.getApplicationContext();
        new Thread(new Runnable() {
            public void run() { grantProjectMediaByRoot(app); }
        }, "ht-appops").start();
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
            return;
        }
        // 换了新令牌：必须停掉旧投影（旧 token 已废），否则新 token 建不出来
        if (resultData != null && !sameIntent(resultData, data)) forceStopProjection();
        resultCode = code;
        resultData = data;
        L.i("截屏授权成功（令牌仅在本次进程内有效：Android 不允许跨进程持久化 Binder 凭据）");
    }

    //------------------------------------------------------------------
    // 关于「只点一次授权」
    //
    // 曾经的实现尝试把 resultData 用 Parcel.marshall() 存进 SharedPreferences，
    // 结果必然失败：
    //   java.lang.RuntimeException: Tried to marshall a Parcel that contained Binder objects.
    // 原因：resultData 的 extras 里装的是 system_server 侧的 IMediaProjection Binder 凭据，
    // Parcel.marshall() 明确禁止序列化 Binder（这是 Android 的安全设计，不是我们的 bug）。
    // 也就是说 MediaProjection 令牌**在原理上无法跨进程复用**，进程一死就必须重新授权。
    //
    // 因此「只点一次」的正确解法是**放弃 MediaProjection**，改用无障碍截屏：
    // 无障碍授权来自系统「无障碍」开关，开一次长期有效（见 HtAccessibility.screenshotPng）。
    // 截图优先级：screencap → 无障碍截屏(API30+) → MediaProjection。
    // Android 11+ 设备上第二条通常就能一直用，完全不需要点截屏授权。
    //------------------------------------------------------------------

    //------------------------------------------------------------------
    // 清理旧版本残留的（永远无效的）持久化令牌数据
    //------------------------------------------------------------------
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

    /**
     * 截屏并保存到 outFile。返回是否成功。
     */
    public static synchronized boolean capture(Context ctx, File outFile) {
        if (Build.VERSION.SDK_INT < 21) return false;
        MediaProjection mp = ensureProjection(ctx);
        if (mp == null) return false;
        ImageReader reader = null;
        VirtualDisplay vd = null;
        // reader 被 finally 关掉后，handler 线程里可能还有一次排队的回调；
        // 此时再 acquireLatestImage() 会抛 "Image is already closed"。这只是关流的回声，
        // 不是截图失败——用 closed 标志静默丢弃，避免日志里出现误导性的 E 行。
        final boolean[] closed = {false};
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
                    if (closed[0]) return;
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
                        if (!closed[0]) L.e("截屏保存失败: " + t);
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
            if (vd == null) {
                L.e("createVirtualDisplay 返回 null（投影已被系统停止或令牌失效），本次放弃");
                return false;
            }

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
            return ok;
        } catch (Throwable t) {
            L.e("截屏失败: " + t);
            return false;
        } finally {
            // 关键：任何异常路径都要释放 VirtualDisplay / ImageReader，
            // 否则连续截图失败会堆积 GraphicBuffer 导致进程 OOM 闪退。
            closed[0] = true;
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
        // reader 被 finally 关掉后，handler 线程里可能还有一次排队的回调；
        // 此时再 acquireLatestImage() 会抛 "Image is already closed"。这只是关流的回声，
        // 不是截图失败——用 closed 标志静默丢弃，避免日志里出现误导性的 E 行。
        final boolean[] closed = {false};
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
                    if (closed[0]) return;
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
                        if (!closed[0]) L.e("内存截屏失败: " + t);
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
            if (vd == null) {
                L.e("createVirtualDisplay 返回 null（投影已被系统停止或令牌失效），本次放弃");
                return null;
            }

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
            if (!got) L.w("captureBytes 未拿到图像帧（投影可能被系统停止或合成超时）");
            return got ? result[0] : null;
        } catch (Throwable t) {
            L.e("内存截屏异常: " + t);
            return null;
        } finally {
            // 任何异常路径都释放，避免连续失败堆积 GraphicBuffer → OOM 闪退。
            closed[0] = true;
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

    /**
     * 授权成功后的即时验证：后台截一张小图，确认这次令牌真的能取到画面。
     *
     * 为什么需要：安卓 9/10 没有无障碍截屏（API 30+ 才有），screencap 又要求 root 或 shell，
     * MediaProjection 是唯一通道。但系统弹窗点完「立即开始」不代表一定能取到帧
     * （部分 ROM 的投影被电源策略/SELinux 限制），必须真截一张才知道。
     * 这里把结论写进日志并返回给界面，避免用户反复点授权却不知道卡在哪。
     */
    public static String warmUp(Context ctx) {
        try {
            byte[] b = captureBytesWithRetry(ctx, 70);
            if (b != null && b.length > 64) {
                L.i("截屏预热成功: " + b.length + " 字节，MediaProjection 通道可用");
                return "截屏可用（" + Math.max(1, b.length / 1024) + " KB）";
            }
            L.e("截屏预热失败：授权已保存但取不到画面（" + authReason() + "）");
            return "授权成功但取不到画面，请重开 App 再点一次授权";
        } catch (Throwable t) {
            L.e("截屏预热异常: " + t);
            return "授权成功但验证异常：" + t;
        }
    }

    /**
     * 服务启动时打印截屏通道状态诊断。
     *
     * 注意：这里**不再尝试恢复历史授权**——MediaProjection 的令牌含 Binder，
     * Parcel.marshall() 会抛 "Tried to marshall a Parcel that contained Binder objects"，
     * 原理上无法跨进程持久化。真正「只点一次」靠的是无障碍截屏（API 30+），
     * 那条通道由系统「无障碍」开关授权，开机/重启持续有效。
     */
    public static void restore(Context ctx) {
        L.i("截屏授权状态（进程内）: " + authReason());
        if (HtAccessibility.canShot()) {
            L.i("截屏将优先走无障碍通道（免截屏授权，无需点「截屏授权」）");
        } else if (!authorized()) {
            L.i("本机不支持无障碍截屏（需 Android 11+），截图前需点一次「截屏授权」");
        }
    }
}
