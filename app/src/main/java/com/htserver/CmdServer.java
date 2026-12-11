package com.htserver;

import java.util.Map;

/**
 * 8765 命令服务：客户端 POST http://ip:8765/  body k=<命令>，返回文本结果。
 *
 * 单端口模式：图片端口与命令端口填成同一个数字时，本服务同时承担
 * {@link ImageServer} 的两条图片路由（POST /shot 与 GET /file/Download/*），
 * 整机只监听一个 TCP 端口，路由器/防火墙只放行一个端口也能用。
 */
public final class CmdServer extends TinyHttpServer {
    private final CommandDispatcher dispatcher;
    /** 单端口模式下复用图片路由（只做路由、不单独监听）；双端口模式为 null。 */
    private final ImageServer imgRouter;

    public CmdServer(int port, CommandDispatcher dispatcher) {
        this(port, dispatcher, null);
    }

    public CmdServer(int port, CommandDispatcher dispatcher, ImageServer imgRouter) {
        super(port);
        this.dispatcher = dispatcher;
        this.imgRouter = imgRouter;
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
        if (imgRouter != null && isImageRequest(method, path)) {
            return imgRouter.handle(method, path, params, body);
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
