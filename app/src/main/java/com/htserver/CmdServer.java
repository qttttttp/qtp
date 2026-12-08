package com.htserver;

import java.util.Map;

/** 8765 命令服务：客户端 POST http://ip:8765/  body k=<命令>，返回文本结果。 */
public final class CmdServer extends TinyHttpServer {
    private final CommandDispatcher dispatcher;

    public CmdServer(int port, CommandDispatcher dispatcher) {
        super(port);
        this.dispatcher = dispatcher;
    }

    @Override
    protected Response handle(String method, String path,
                              Map<String, String> params, String body) {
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
