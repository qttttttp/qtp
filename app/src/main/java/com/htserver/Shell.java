package com.htserver;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

/**
 * Shell 命令执行层。
 * - 有 root：用 su -c 执行（按键/点击/截图必需）
 * - 无 root：用普通 sh 执行（仅能跑 pm list 这类无特权命令，输入注入会返回权限错误）
 * 所有执行都串行化（synchronized），避免并发命令互相干扰。
 */
public final class Shell {
    private static Boolean rootCache = null;

    private Shell() {}

    /** 环境变化后重置检测结果（界面「重新检测」按钮调用）。 */
    public static synchronized void resetRootCache() {
        rootCache = null;
    }

    /** 检测 root：执行 id，输出含 uid=0 即认为有 root。 */
    public static synchronized boolean hasRoot() {
        if (rootCache != null) return rootCache;
        String out = execRaw("id", 3000, false);
        rootCache = out.contains("uid=0");
        L.i("root 检测: " + (rootCache ? "有 root (" + out.trim() + ")" : "无 root"));
        return rootCache;
    }

    /** 公开执行入口：root 可用自动用 su，否则普通 sh。 */
    public static synchronized String exec(String cmd, long timeoutMs) {
        return execRaw(cmd, timeoutMs, true);
    }

    private static String execRaw(String cmd, long timeoutMs, boolean useRoot) {
        boolean su = useRoot && hasRoot();
        String inner = su ? ("su -c " + shQuote(cmd)) : cmd;
        // 合并 stderr 到 stdout，方便把权限错误显示到界面
        String full = "/system/bin/sh -c " + shQuote(inner + " 2>&1");
        try {
            Process p = Runtime.getRuntime().exec(full);
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            br.close();
            boolean ended = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!ended) {
                p.destroy();
                sb.append("[超时]");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "[执行失败] " + t;
        }
    }

    /** POSIX 单引号转义，兼容含空格/中文/引号的命令。 */
    private static String shQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
