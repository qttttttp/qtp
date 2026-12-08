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

    public ImageServer(int port, File shotDir) {
        super(port);
        this.shotDir = shotDir;
    }

    @Override
    protected Response handle(String method, String path,
                              Map<String, String> params, String body) {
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
