package com.htserver;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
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

    /**
     * 二进制执行：读取命令 stdout 的原始字节（供 screencap -p 内存截图用）。
     * 与 exec() 不同：不经过 UTF-8 文本解码、不合并 stderr（否则会污染 PNG）。
     * 自动识别并修复 screencap 经管道输出的 \r\n 污染（标准 PNG 签名只有 \n）。
     * 返回 null 表示失败或超时。
     */
    public static synchronized byte[] execBytes(String cmd, long timeoutMs) {
        boolean su = hasRoot();
        String inner = su ? ("su -c " + shQuote(cmd)) : cmd;
        String full = "/system/bin/sh -c " + shQuote(inner);
        try {
            Process p = Runtime.getRuntime().exec(full);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            InputStream is = p.getInputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            is.close();
            boolean ended = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!ended) { p.destroy(); return null; }
            byte[] raw = bos.toByteArray();
            if (raw.length < 8) return null;
            // PNG 签名: 89 50 4E 47 0D 0A 1A 0A
            byte[] sig = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
            boolean okSig = true;
            for (int i = 0; i < 8; i++) if (raw[i] != sig[i]) { okSig = false; break; }
            if (!okSig) {
                // 疑似 \r\n 污染：每个 0A 前多了一个 0D，去掉后重试
                ByteArrayOutputStream fixed = new ByteArrayOutputStream();
                for (int i = 0; i < raw.length; i++) {
                    if (raw[i] == 0x0D && i + 1 < raw.length && raw[i + 1] == 0x0A) continue;
                    fixed.write(raw[i]);
                }
                byte[] fb = fixed.toByteArray();
                if (fb.length >= 8) {
                    boolean ok2 = true;
                    for (int i = 0; i < 8; i++) if (fb[i] != sig[i]) { ok2 = false; break; }
                    if (ok2) raw = fb;
                }
            }
            return raw;
        } catch (Throwable t) {
            L.e("execBytes 失败: " + t);
            return null;
        }
    }

    /** POSIX 单引号转义，兼容含空格/中文/引号的命令。 */
    private static String shQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
