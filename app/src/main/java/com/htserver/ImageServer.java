package com.htserver;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Map;

/**
 * 8888 图片服务：客户端 GET http://ip:8888/file/Download/<stamp>.png
 * 路径前缀可配置（客户端 IMG_DIR 默认 /file/Download/），这里固定接受该前缀。
 */
public final class ImageServer extends TinyHttpServer {
    private static final String PREFIX = "/file/Download/";
    private final File shotDir;
    private final CommandDispatcher dispatcher;

    public ImageServer(int port, File shotDir, CommandDispatcher dispatcher) {
        super(port);
        this.shotDir = shotDir;
        this.dispatcher = dispatcher;
    }

    /** 兼容旧构造（无 dispatcher 时 /shot 返回 503，客户端可回退到文件方式）。 */
    public ImageServer(int port, File shotDir) {
        this(port, shotDir, null);
    }

    @Override
    protected Response handle(String method, String path,
                              Map<String, String> params, String body) {
        // 一次请求直传：POST /shot?q=<0..100> → 内存截图 → 图片字节直接作为响应体（不落盘）
        //   q=0 或省略：PNG（取点定帧，无损）；q=1..100：JPEG（高频预览，快且小）
        if ("POST".equalsIgnoreCase(method) && "/shot".equals(path)) {
            if (dispatcher == null) return Response.text(503, "no dispatcher");
            int q = 0;
            String qs = params.get("q");
            if (qs != null) {
                try { q = Integer.parseInt(qs.trim()); } catch (Exception ignored) {}
                if (q < 0 || q > 100) q = 0;
            }
            byte[] img = dispatcher.screenshotBytes(q);
            if (img == null || img.length < 64) return Response.text(500, "screenshot failed");
            // v119: 回传降采样前的原始截图尺寸（X-Screen-W/H），客户端据此把图上的点
            // 换算回电视端 input tap 坐标；v32 加 max=1280 后客户端误把降采样图坐标
            // 直接当物理坐标发，导致点击位置整体偏移（1920 屏差 1.5 倍、4K 差 3 倍）。
            int rawW = 0, rawH = 0;
            android.graphics.Bitmap bmp = null;
            try {
                bmp = android.graphics.BitmapFactory.decodeByteArray(img, 0, img.length);
                if (bmp != null) { rawW = bmp.getWidth(); rawH = bmp.getHeight(); }
            } catch (Throwable ignored) {}
            // v104: 支持 max 参数降采样，取点图不需要全尺寸，缩小后传输快很多
            int max = 0;
            String ms = params.get("max");
            if (ms != null) { try { max = Integer.parseInt(ms.trim()); } catch (Exception ignored) {} }
            if (max > 0 && bmp != null && bmp.getWidth() > max) {
                try {
                    float scale = max / (float) bmp.getWidth();
                    int nw = max;
                    int nh = Math.max(1, Math.round(bmp.getHeight() * scale));
                    android.graphics.Bitmap scaled = android.graphics.Bitmap.createScaledBitmap(bmp, nw, nh, true);
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    scaled.compress(q > 0 ? android.graphics.Bitmap.CompressFormat.JPEG : android.graphics.Bitmap.CompressFormat.PNG, q > 0 ? q : 100, bos);
                    scaled.recycle();
                    if (bos.size() > 64) img = bos.toByteArray();
                } catch (Throwable ignored) {
                }
            }
            if (bmp != null) bmp.recycle();
            if (rawW <= 0 || rawH <= 0) {
                int[] scr = dispatcher.rawScreenSize();
                rawW = scr[0]; rawH = scr[1];
            }
            // 按实际字节判定类型：截图单飞后，预览请求可能拿到上一帧（PNG/JPEG 不确定），
            // 写死 content-type 会让客户端按错格式解码。
            boolean isPng = img.length > 2 && img[0] == (byte) 0x89 && img[1] == 0x50;
            return Response.raw(200, isPng ? "image/png" : "image/jpeg", img)
                    .withHeader("X-Screen-W", String.valueOf(rawW))
                    .withHeader("X-Screen-H", String.valueOf(rawH));
        }
        if (!"GET".equalsIgnoreCase(method)) return Response.text(405, "GET only");
        if (!path.startsWith(PREFIX)) return Response.text(404, "Not found");
        String name = path.substring(PREFIX.length());
        if (name.length() == 0 || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
            return Response.text(404, "Invalid path");
        }
        File f = new File(shotDir, name);
        if (!f.exists() || !f.isFile()) return Response.text(404, "Not found");
        try {
            byte[] data = readAll(f);
            return Response.png(200, data);
        } catch (Exception e) {
            L.e("读图失败 " + name + ": " + e);
            return Response.text(500, "Read error");
        }
    }

    private static byte[] readAll(File f) throws Exception {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }
}
