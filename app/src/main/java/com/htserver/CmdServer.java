package com.htserver;

import java.util.Map;

/**
 * 8765 命令服务：客户端 POST http://ip:8765/  body k=<命令>，返回文本结果。
 *
 * 单端口模式：图片端口与命令端口填成同一个数字时，本服务同时承担
 * {@link ImageServer} 的两条图片路由（POST /shot 与 GET /file/Download/*），
 * 整机只监听一个 TCP 端口，路由器/防火墙只放行一个端口也能用。
 *
 * 文件仓库路由（与 ht遥控「文件」模块配套，路径映射见 FileManager）：
 *   POST /f/upload?p=<相对路径>  body=原始字节  → 保存文件（apk 保存后按配置安装；
 *                                              .sh/.bash 保存后按 run= 参数或全局开关决定是否执行）
 *   GET  /f/list?p=<相对路径>    → 该目录直接子项 JSON（懒加载，点目录才请求）
 *   其余文件命令仍走通用 k= 通道：~文件列表~ / ~文件删除~ / ~文件安装~ / ~文件执行~
 *   GET  /f/download?p=<相对路径> → 原始字节（二进制，供客户端下载）
 */
public final class CmdServer extends TinyHttpServer {
    private final CommandDispatcher dispatcher;
    /** 单端口模式下复用图片路由（只做路由、不单独监听）；双端口模式为 null。 */
    private final ImageServer imgRouter;
    private final FileManager files;

    public CmdServer(int port, CommandDispatcher dispatcher) {
        this(port, dispatcher, null);
    }

    public CmdServer(int port, CommandDispatcher dispatcher, ImageServer imgRouter) {
        super(port);
        this.dispatcher = dispatcher;
        this.imgRouter = imgRouter;
        this.files = (dispatcher == null) ? null : dispatcher.fileManager();
    }

    /** 是否属于图片服务的请求（截图直传 / 截图文件下载）。 */
    private static boolean isImageRequest(String method, String path) {
        if (path == null) return false;
        if ("POST".equalsIgnoreCase(method) && "/shot".equals(path)) return true;
        return "GET".equalsIgnoreCase(method) && path.startsWith("/file/Download/");
    }

    @Override
    protected Response handle(String method, String path,
                              Map<String, String> params, String body) {
        return handleBytes(method, path, params, body, null);
    }

    @Override
    protected Response handleBytes(String method, String path,
                                   Map<String, String> params, String body, byte[] rawBody) {
        if (imgRouter != null && isImageRequest(method, path)) {
            return imgRouter.handle(method, path, params, body);
        }
        // v42: 内置 ht遥控 APK 下载（二维码扫码走这里）
        if ("GET".equalsIgnoreCase(method) && ("/htremote.apk".equals(path) || "/download/htremote".equals(path))) {
            byte[] apk = null;
            try {
                java.io.InputStream in = dispatcher.ctx().getAssets().open("htremote.apk");
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16384]; int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                apk = bo.toByteArray();
            } catch (Throwable t) { L.w("读取内置 htremote.apk 失败: " + t); }
            if (apk == null || apk.length == 0) return Response.text(404, "未内置 htremote.apk");
            return Response.raw(200, "application/vnd.android.package-archive", apk);
        }
        // 目录列表（懒加载：客户端点开某个目录才请求这一层，避免全盘扫描）
        if ("GET".equalsIgnoreCase(method) && "/f/list".equals(path)) {
            if (files == null) return Response.text(503, "no file manager");
            String p = params.get("p");
            return Response.text(200, files.listDirJson(p == null ? "" : p));
        }
        // 文件下载：GET /f/download?p=<相对路径> → 原始字节
        if ("GET".equalsIgnoreCase(method) && "/f/download".equals(path)) {
            if (files == null) return Response.text(503, "no file manager");
            String p = params.get("p");
            if (p == null || p.trim().length() == 0) return Response.text(400, "ERR: 缺少 p 参数");
            byte[] data = files.read(p);
            if (data == null) {
                L.w("下载失败，文件不存在: " + p + " @" + files.root().getAbsolutePath());
                return Response.text(404, "not found: " + p + "（仓库根目录 " + files.root().getAbsolutePath() + "）");
            }
            L.i("下载 " + p + " (" + data.length + "B)");
            return Response.raw(200, "application/octet-stream", data);
        }
        // 文件上传：POST /f/upload?p=<相对路径>  body=二进制 → 保存；apk 按配置安装
        if ("POST".equalsIgnoreCase(method) && "/f/upload".equals(path)) {
            if (files == null) return Response.text(503, "no file manager");
            String p = params.get("p");
            if (p == null || p.trim().length() == 0) {
                return Response.text(400, "ERR: 缺少 p 参数（上传目标路径为空）");
            }
            int got = (rawBody == null) ? 0 : rawBody.length;
            L.i("收到上传 p=" + p + " body=" + got + "B");
            if (got == 0) {
                // 旧版本客户端偶尔没把文件内容发上来（chunked / 长度未知），
                // 直接落 0 字节文件会让人以为「上传成功却没文件」，这里明确报错。
                return Response.text(400, "ERR: 收到 0 字节（请求体为空，客户端未发送文件内容）");
            }
            String saved = files.write(p, rawBody);
            if (saved.startsWith("ERR")) return Response.text(400, saved);
            // apk 立即安装（保留上传结果 + 安装结果）
            if (FileManager.isApk(p) && Prefs.fileAutoInstall(dispatcher.ctx())) {
                saved = saved + " | " + files.installApk(p);
            }
            // sh 脚本：按开关或单次参数决定是否立刻由服务端执行
            //   run=1 → 本次强制执行（不管全局开关）
            //   run=0 → 本次强制不执行
            //   不带 run → 看全局开关 file_auto_run_sh（默认关）
            if (FileManager.isSh(p)) {
                String run = params.get("run");
                boolean want;
                if (run != null && run.trim().length() > 0) {
                    String rv = run.trim().toLowerCase(java.util.Locale.US);
                    want = "1".equals(rv) || "true".equals(rv) || "yes".equals(rv) || "on".equals(rv);
                } else {
                    want = Prefs.fileAutoRunSh(dispatcher.ctx());
                }
                if (want) {
                    L.i("上传脚本并按请求执行 p=" + p);
                    saved = saved + " | " + files.runSh(p);
                } else {
                    saved = saved + " | 脚本已保存（未执行，run=1 可立即执行）";
                }
            }
            return Response.text(200, saved);
        }
        if (!"POST".equalsIgnoreCase(method)) {
            // 客户端扫描阶段只做 TCP 连接探测，GET 给个 200 即可
            return Response.text(200, "ht server");
        }
        String k = params.get("k");
        if (k == null || k.length() == 0) k = body; // 兼容未带 k= 前缀的裸 body
        String result = dispatcher.dispatch(k);
        L.i("POST k=" + k + " -> " + (result == null ? "" : result.trim()));
        return Response.text(200, result == null ? "" : result);
    }
}
