package com.htserver;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * Shell 命令执行层。
 * - 有 root：用 su -c 执行（按键/点击/截图必需）
 * - 无 root：用普通 sh 执行（仅能跑 pm list 这类无特权命令，输入注入会返回权限错误）
 * 所有执行都串行化（synchronized），避免并发命令互相干扰。
 */
public final class Shell {
    private static volatile Boolean rootCache = null;
    /**
     * 普通命令锁（按键/点击/文本等，短命令）：与截图锁分开。
     * 旧版所有 exec 都用 static synchronized（Shell.class 单锁），而 root 截图 screencap
     * 最长可达 8 秒且持锁 —— 图片端口截图时，命令端口的音量/按键全部排队等待，
     * 表现为「连点几次音量后卡死 / 传输几次连不上」。拆成两把锁后互不饿死。
     */
    private static final Object CMD_LOCK = new Object();
    /** 截图专用锁：screencap 走这把，不占用短命令锁。 */
    private static final Object CAPTURE_LOCK = new Object();

    private Shell() {}

    /** 环境变化后重置检测结果（界面「重新检测」按钮调用）。 */
    public static synchronized void resetRootCache() {
        rootCache = null;
    }

    /** 检测 root：执行 id，输出含 uid=0 即认为有 root。缓存命中直接返回，不争锁。 */
    public static boolean hasRoot() {
        Boolean c = rootCache;                 // volatile 读，命中即返回，避免每条命令都同步
        if (c != null) return c;
        synchronized (CMD_LOCK) {
            if (rootCache != null) return rootCache;
            String out = execRaw("id", 3000, false);
            rootCache = out.contains("uid=0");
            L.i("root 检测: " + (rootCache ? "有 root (" + out.trim() + ")" : "无 root"));
            return rootCache;
        }
    }

    /** 公开执行入口：root 可用自动用 su，否则普通 sh。持短命令锁。 */
    public static String exec(String cmd, long timeoutMs) {
        synchronized (CMD_LOCK) {
            return execRaw(cmd, timeoutMs, true);
        }
    }

    private static String execRaw(String cmd, long timeoutMs, boolean useRoot) {
        boolean su = useRoot && hasRoot();
        String inner = su ? ("su -c " + shQuote(cmd)) : cmd;
        // 合并 stderr 到 stdout，方便把权限错误显示到界面
        String full = "/system/bin/sh -c " + shQuote(inner + " 2>&1");
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(full);
            byte[] out = pump(p, timeoutMs);
            if (out == null) return "[超时]";
            return new String(out, "UTF-8");
        } catch (Throwable t) {
            if (p != null) killProcessTree(p);
            return "[执行失败] " + t;
        }
    }

    /**
     * 后台线程读 stdout、排空 stderr，主线程带超时 waitFor。
     * 返回 stdout 全部字节；超时/失败返回 null 并强杀进程树。
     *
     * 关键：绝不能在主线程直接阻塞 read()——一旦 input/su/screencap 子进程卡住，
     * 主线程会永久持有 Shell 的 synchronized 锁 → 后续所有按键/截图/剪贴板全部卡死，
     * 表现为「连点几次音量服务端就假死」。也不能「先 waitFor 再读」——
     * screencap 这类大输出会写满管道阻塞、永远等不到进程退出。
     */
    private static byte[] pump(Process p, long timeoutMs) {
        final InputStream is = p.getInputStream();
        final ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Thread reader = new Thread(new Runnable() {
            @Override public void run() {
                byte[] buf = new byte[8192];
                int n;
                try {
                    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                    is.close();
                } catch (Throwable ignored) {}
            }
        }, "sh-reader");
        reader.setDaemon(true);
        reader.start();
        // 排空 stderr，防止管道写满导致子进程阻塞（文本命令已 2>&1，这里主要兜底二进制命令）
        final InputStream es = p.getErrorStream();
        Thread drainer = new Thread(new Runnable() {
            @Override public void run() {
                byte[] buf = new byte[4096];
                try {
                    while (es.read(buf) > 0) { }
                    es.close();
                } catch (Throwable ignored) {}
            }
        }, "sh-drainer");
        drainer.setDaemon(true);
        drainer.start();

        boolean ended;
        try {
            ended = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ended = false;
        }
        if (!ended) {
            killProcessTree(p);
            try { reader.join(300); } catch (Throwable ignored) {}
            return null;
        }
        // 进程正常退出后，给读线程一点时间把管道剩余数据读完
        try { reader.join(500); } catch (Throwable ignored) {}
        return bos.toByteArray();
    }

    /**
     * 强制结束进程树。Runtime.exec 的进程若有 su/sh 子进程，单 p.destroy() 常常杀不干净，
     * 残留进程会继续占着管道导致卡死。API 21+ 用 destroyForcibly，低版本回退 destroy。
     */
    private static void killProcessTree(Process p) {
        if (p == null) return;
        try { p.destroy(); } catch (Throwable ignored) {}
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            try { p.destroyForcibly(); } catch (Throwable ignored) {}
        }
    }

    /**
     * 二进制执行：读取命令 stdout 的原始字节（供 screencap -p 内存截图用）。
     * 与 exec() 不同：不经过 UTF-8 文本解码、不合并 stderr（否则会污染 PNG）。
     * 自动识别并修复 screencap 经管道输出的 \r\n 污染（标准 PNG 签名只有 \n）。
     * 返回 null 表示失败或超时。
     */
    public static byte[] execBytes(String cmd, long timeoutMs) {
        // 用独立的截图锁：screencap 可长达 8 秒，不能占用短命令锁 CMD_LOCK，
        // 否则图片端口截图期间命令端口的音量/按键全部饿死。
        synchronized (CAPTURE_LOCK) {
        boolean su = hasRoot();
        String inner = su ? ("su -c " + shQuote(cmd)) : cmd;
        String full = "/system/bin/sh -c " + shQuote(inner);
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(full);
            byte[] raw = pump(p, timeoutMs);
            if (raw == null || raw.length < 8) return null;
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
            if (p != null) killProcessTree(p);
            return null;
        }
        }
    }

    /** POSIX 单引号转义，兼容含空格/中文/引号的命令。 */
    private static String shQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
