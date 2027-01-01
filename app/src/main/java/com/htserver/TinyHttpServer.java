package com.htserver;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 轻量 HTTP 服务：基于 JDK ServerSocket，零第三方依赖（安卓 4.0 无兼容问题）。
 * 只实现客户端需要的 POST 表单 + GET 静态文件；每次响应后关闭连接。
 */
public abstract class TinyHttpServer {
    private final int port;
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private volatile boolean running = false;
    /** 监听已被系统/厂商管控关闭（hibernation close sockets）后置位，等上层重建。 */
    private volatile boolean dead = false;

    protected TinyHttpServer(int port) {
        this.port = port;
    }

    public int port() {
        return port;
    }

    /** 监听是否仍然有效（端口还在 accept）。被系统休眠关掉 socket 后返回 false。 */
    public boolean isAlive() {
        ServerSocket ss = serverSocket;
        return running && !dead && ss != null && !ss.isClosed() && ss.isBound();
    }

    public void start() throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port)); // 监听所有网卡，手机/电视同 WiFi 可访问
        serverSocket = ss;
        // 20 线程：截图已做单飞，其余线程只处理点击/按键等轻量命令。
        // 旧值 8 在取点视图连点 + 预览轮询时会被慢截图占满，导致命令排队（表现为服务端卡死）。
        pool = Executors.newFixedThreadPool(20);
        running = true;
        Thread accept = new Thread(new AcceptLoop(), "ht-http-" + port);
        accept.setDaemon(true);
        accept.start();
        L.i("HTTP 服务已启动 :" + port);
    }

    public void stop() {
        boolean was = running;
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        if (pool != null) pool.shutdownNow();
        if (was) L.i("HTTP 服务已停止 :" + port);
    }

    private class AcceptLoop implements Runnable {
        public void run() {
            int errs = 0;
            while (running) {
                try {
                    final Socket s = serverSocket.accept();
                    errs = 0;
                    try {
                        pool.execute(new Runnable() {
                            public void run() {
                                serve(s);
                            }
                        });
                    } catch (Throwable t) {
                        // 入队失败（服务正在停止等）不能把 accept 线程带崩，
                        // 否则端口还在监听却再也没人 accept → 客户端表现为「连接被拒/卡死」。
                        L.e("HTTP 任务入队失败: " + t + "，关闭本次连接");
                        try { s.close(); } catch (IOException ignored) {}
                    }
                } catch (IOException e) {
                    if (!running) break;
                    ServerSocket ss = serverSocket;
                    // 休眠被 close sockets 后，底层 fd 已关但 ServerSocket 对象未必标记 isClosed，
                    // 所以再加「连续 5 次快速失败」兜底：此时 accept 会毫秒级返回异常。
                    if (ss == null || ss.isClosed() || ++errs >= 5) {
                        // 典型场景：华为 hibernation 的「close sockets」把所有 fd 关掉，
                        // 此时 accept 会一直抛异常。旧代码会 while(running) 空转刷日志烧 CPU；
                        // 现在直接退出，由 HtService 的端口巡检重建监听。
                        dead = true;
                        L.w("端口 " + port + " 监听已被系统关闭（休眠/管控），等待自动重建");
                        break;
                    }
                    L.e("accept :" + port + " -> " + e);
                } catch (Throwable t) {
                    // 任何非 IO 异常都只记录，保证 accept 循环继续存活
                    if (running) L.e("accept 异常 :" + port + " -> " + t);
                }
            }
        }
    }

    private void serve(Socket s) {
        try {
            s.setSoTimeout(6000);
            InputStream in = s.getInputStream();
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.length() == 0) return;

            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String path = parts.length > 1 ? parts[1] : "/";

            String contentType = "";
            int contentLength = 0;
            boolean chunked = false;
            String line;
            while ((line = readLine(in)) != null && line.length() > 0) {
                String low = line.toLowerCase(Locale.US);
                if (low.startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
                    } catch (NumberFormatException ignored) {
                    }
                } else if (low.startsWith("content-type:")) {
                    contentType = line.substring(line.indexOf(':') + 1).trim();
                } else if (low.startsWith("transfer-encoding:") && low.contains("chunked")) {
                    chunked = true;
                }
            }
            if (contentLength < 0) contentLength = 0;
            // 文件上传（apk 可达数百 MB）单独放宽上限；普通命令仍限制 1MB 防滥用
            int maxBody = (rawPathHas(method, path, "/f/upload")) ? (512 * 1024 * 1024) : (1024 * 1024);
            if (contentLength > maxBody) contentLength = maxBody;

            byte[] bodyBytes;
            int off;
            if (chunked) {
                // 分块传输：客户端的 HttpURLConnection 在拿不到文件大小时会自动用 chunked，
                // 旧代码只看 Content-Length → 读到 0 字节却仍然回 OK，表现为「上传成功但文件是空的」。
                bodyBytes = readChunked(in, maxBody);
                off = bodyBytes.length;
            } else {
                bodyBytes = new byte[contentLength];
                off = 0;
                while (off < contentLength) {
                    int n = in.read(bodyBytes, off, contentLength - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            // 文本命令才解码为 String；大二进制（文件上传）只保留原始字节，避免 UTF-8 解码浪费/OOM
            String body = (off <= 256 * 1024)
                    ? new String(bodyBytes, 0, off, "UTF-8") : "";
            byte[] rawBody = (off == bodyBytes.length) ? bodyBytes : java.util.Arrays.copyOf(bodyBytes, off);

            String query = "";
            int q = path.indexOf('?');
            if (q >= 0) {
                query = path.substring(q + 1);
                path = path.substring(0, q);
            }
            try {
                path = URLDecoder.decode(path, "UTF-8");
            } catch (Exception ignored) {
            }

            Map<String, String> params = new HashMap<String, String>();
            parseParams(query, params);
            if (contentType.contains("x-www-form-urlencoded")) parseParams(body, params);

            Response resp = handleBytes(method, path, params, body, rawBody);
            write(s.getOutputStream(), resp);
        } catch (Throwable t) {
            L.e("HTTP 处理异常 :" + port + " -> " + t);
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    protected abstract Response handle(String method, String path,
                                       Map<String, String> params, String body);

    /** 带原始二进制 body 的处理入口；默认回退到文本 handle（子类可覆写以支持文件上传）。 */
    protected Response handleBytes(String method, String path,
                                   Map<String, String> params, String body, byte[] rawBody) {
        return handle(method, path, params, body);
    }

    /** body 上限判断用：path 是否已去掉 query 都兼容（这里 path 尚含 query）。 */
    private static boolean rawPathHas(String method, String path, String prefix) {
        return path != null && path.startsWith(prefix);
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
            if (baos.size() > 8192) break;
        }
        if (b == -1 && baos.size() == 0) return null;
        return baos.toString("UTF-8");
    }

    /** 读取 chunked 请求体：每块 "长度(十六进制)[;扩展]\r\n 数据 \r\n"，以 0 长度块结束。 */
    private static byte[] readChunked(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String szLine = readLine(in);
            if (szLine == null) break;
            szLine = szLine.trim();
            if (szLine.length() == 0) continue;
            int semi = szLine.indexOf(';');
            if (semi >= 0) szLine = szLine.substring(0, semi);
            int size;
            try {
                size = Integer.parseInt(szLine.trim(), 16);
            } catch (NumberFormatException e) {
                break;
            }
            if (size <= 0) {
                readLine(in); // 末尾空行
                break;
            }
            byte[] buf = new byte[size];
            int off = 0;
            while (off < size) {
                int n = in.read(buf, off, size - off);
                if (n < 0) break;
                off += n;
            }
            if (off > 0) out.write(buf, 0, off);
            readLine(in); // 块尾 CRLF
            if (out.size() > max) break;
        }
        return out.toByteArray();
    }

    private static void parseParams(String s, Map<String, String> out) {
        if (s == null || s.length() == 0) return;
        for (String pair : s.split("&")) {
            int i = pair.indexOf('=');
            if (i < 0) continue;
            try {
                out.put(URLDecoder.decode(pair.substring(0, i), "UTF-8"),
                        URLDecoder.decode(pair.substring(i + 1), "UTF-8"));
            } catch (Exception ignored) {
            }
        }
    }

    private static void write(OutputStream os, Response r) throws IOException {
        String reason;
        if (r.status == 200) reason = "OK";
        else if (r.status == 204) reason = "No Content";
        else if (r.status == 404) reason = "Not Found";
        else if (r.status == 405) reason = "Method Not Allowed";
        else reason = "Error";
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(r.status).append(' ').append(reason).append("\r\n");
        head.append("Content-Type: ").append(r.contentType).append("\r\n");
        head.append("Content-Length: ").append(r.data.length).append("\r\n");
        if (r.headers != null) {
            for (Map.Entry<String, String> e : r.headers.entrySet()) {
                head.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        head.append("Connection: close\r\n\r\n");
        os.write(head.toString().getBytes("UTF-8"));
        os.write(r.data);
        os.flush();
    }

    public static final class Response {
        public final int status;
        public final String contentType;
        public final byte[] data;
        /** v119: 附加响应头（如 /shot 回传原始截图尺寸 X-Screen-W/H）。 */
        public final Map<String, String> headers;

        private Response(int status, String contentType, byte[] data) {
            this(status, contentType, data, null);
        }

        private Response(int status, String contentType, byte[] data, Map<String, String> headers) {
            this.status = status;
            this.contentType = contentType;
            this.data = data;
            this.headers = headers;
        }

        public Response withHeader(String name, String value) {
            Map<String, String> h = headers == null
                    ? new HashMap<String, String>() : new HashMap<String, String>(headers);
            h.put(name, value);
            return new Response(status, contentType, data, h);
        }

        public static Response text(int status, String s) {
            return new Response(status, "text/plain; charset=UTF-8",
                    s == null ? new byte[0] : s.getBytes(java.nio.charset.Charset.forName("UTF-8")));
        }

        public static Response png(int status, byte[] b) {
            return new Response(status, "image/png", b == null ? new byte[0] : b);
        }

        /** 任意二进制类型（如 image/jpeg）。 */
        public static Response raw(int status, String contentType, byte[] b) {
            return new Response(status, contentType, b == null ? new byte[0] : b);
        }
    }
}
