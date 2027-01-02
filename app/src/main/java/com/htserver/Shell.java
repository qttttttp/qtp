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
    /** v126: 本地 adb shell 本身就是 uid=0 —— 命令提权走 AdbLocal 直接执行，不走 su。 */
    private static volatile boolean adbRootCache = false;
    /**
     * v134: 本地 su 提不了权（只对 adb/shell 身份放行，App 自身 UID 调用被拒）但「本地 ADB 通道里 su 可用」。
     * 这是 4.4 设备常见形态：ht-server 自己 sh -c su 失败 → 以前永远判「无 root」。
     * 现在探测到后，提权命令统一走 AdbLocal 执行 su -c '...'（adbSuPath 记住 adb 端可用的 su 路径）。
     */
    private static volatile boolean adbSuCache = false;
    private static volatile String adbSuPath = null;
    /** 探测到的 su 绝对路径（Magisk 常只在 /sbin/su，/system/bin/su 不存在）。 */
    private static volatile String suPath = null;
    /**
     * 普通命令锁（按键/点击/文本等，短命令）：与截图锁分开。
     * 旧版所有 exec 都用 static synchronized（Shell.class 单锁），而 root 截图 screencap
     * 最长可达 8 秒且持锁 —— 图片端口截图时，命令端口的音量/按键全部排队等待，
     * 表现为「连点几次音量后卡死 / 传输几次连不上」。拆成两把锁后互不饿死。
     *
     * v131: CMD_LOCK 改 ReentrantLock —— exec() 等锁也计入 timeoutMs 总预算（tryLock），
     * 前一条卡住的命令最多把后一条拖到「自己的预算」而不是「前一条的剩余超时 + 自己的超时」。
     */
    private static final java.util.concurrent.locks.ReentrantLock CMD_LOCK =
            new java.util.concurrent.locks.ReentrantLock();
    /** 截图专用锁：screencap 走这把，不占用短命令锁。 */
    private static final Object CAPTURE_LOCK = new Object();

    private Shell() {}

    /** 环境变化后重置检测结果（界面「重新检测」按钮调用）。 */
    public static void resetRootCache() {
        CMD_LOCK.lock();
        try {
            rootCache = null;
            adbRootCache = false;   // v126
            adbSuCache = false;     // v134
            adbSuPath = null;
        } finally {
            CMD_LOCK.unlock();
        }
    }

    /** 当前 root 来源：local-su / adb-root（adb shell 即 uid=0）/ adb-su（adb 通道内 su）/ none。 */
    public static String rootMode() {
        if (!hasRoot()) return "none";
        if (adbRootCache) return "adb-root";
        if (adbSuCache) return "adb-su";
        return "local-su";
    }

    /**
     * 检测 root：必须通过 su 执行 id，输出含 uid=0 才认定有 root。
     * 旧实现调用 execRaw("id", 3000, false)，useRoot=false 时会剥掉 su，
     * 等于以应用自身 UID 执行 id，输出永远是 uid=10xxx，因此永远判定「无 root」；
     * 而 execRaw/execBytes 又要 hasRoot() 为真才敢拼 su -c —— 死循环，root 形同不存在。
     * 现改为：定位 su（/sbin/su、/system/bin/su 等绝对路径 + which su）→ 用该路径执行 su -c id。
     */
    public static boolean hasRoot() {
        Boolean c = rootCache;                 // volatile 读，命中即返回，避免每条命令都同步
        if (c != null) return c;
        CMD_LOCK.lock();
        try {
            if (rootCache != null) return rootCache;
            String out = probeRoot();
            rootCache = out.contains("uid=0");
            if (rootCache) {
                L.i("root 检测: 有 root（本地 su，输出 " + out.trim() + "）");
            } else if (adbEngine && AdbLocal.available()) {
                // v126: 本地 su 无效，但本地 adb shell 本身已是 uid=0（如 /system nosuid 的盒子）
                try {
                    String who = AdbLocal.exec("id", 2500);
                    if (who != null && who.indexOf("uid=0") >= 0) {
                        rootCache = true;
                        adbRootCache = true;
                        L.i("root 检测: 本地 su 无效，本地 ADB 通道即 uid=0，按有 root 处理: " + who.trim());
                    }
                } catch (Throwable ignored) {}
                // v134: 本地 su 被拒，但通过本地 ADB 通道执行 su 能提权（4.4 设备常见：su 只对 shell 放行）
                if (!rootCache) {
                    try {
                        String p = probeAdbSu();
                        if (p != null) {
                            rootCache = true;
                            adbSuCache = true;
                            L.i("root 检测: 有 root（本地 su 不可用，改走本地 ADB 通道内 su: " + p + "）");
                        }
                    } catch (Throwable ignored) {}
                }
            }
            if (!rootCache) {
                L.i("root 检测: 无 root（本地 su: " + out.trim()
                        + (adbEngine && AdbLocal.available() ? "；本地 ADB 通道内 su 也不可用" : "；本地 ADB 通道不可用")
                        + "；若刚在电视上允许过 su / ADB 授权弹窗，请点界面「重新检测」）");
            }
            return rootCache;
        } finally {
            CMD_LOCK.unlock();
        }
    }

    /**
     * v134: 在本地 ADB 通道里找可用的 su 并实测提权（su -c id 输出含 uid=0）。
     * 只走 AdbLocal，不碰本地 su；成功返回 adb 端 su 路径并记入 adbSuPath，失败返回 null。
     */
    private static String probeAdbSu() {
        // 先用 which su 定位（adb shell 的 PATH 与 App 不同）
        try {
            String w = AdbLocal.exec("which su 2>/dev/null", 1800);
            if (w != null) {
                String p = w.trim().split("\\s+")[0];
                if (p.startsWith("/") && adbSuOk(p)) return p;
            }
        } catch (Throwable ignored) {}
        String[] cand = {"/system/xbin/su", "/system/bin/su", "/sbin/su", "su"};
        for (String s : cand) {
            if (adbSuOk(s)) return s;
        }
        return null;
    }

    private static boolean adbSuOk(String path) {
        String out = AdbLocal.exec(shQuote(path) + " -c id", 1800);
        if (out != null && out.indexOf("uid=0") >= 0) {
            adbSuPath = path;
            return true;
        }
        return false;
    }

    /** v134: 把命令包成 adb 通道内的 su 提权形式；stdout/stderr 合并由调用方决定。 */
    private static String adbSuWrap(String cmd) {
        String su = adbSuPath == null ? "su" : adbSuPath;
        return shQuote(su) + " -c " + shQuote(cmd);
    }

    /** 探测 su 可用性：只用绝对路径/which 定位 su，绝不回调 hasRoot()，避免递归。 */
    private static String probeRoot() {
        String p = suPath;
        if (p == null) {
            String[] cand = {"/sbin/su", "/system/bin/su", "/system/xbin/su",
                             "/su/bin/su", "/magisk/.core/bin/su", "/debug_ramdisk/su",
                             "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su"};
            for (String s0 : cand) {
                String r = runSh("if [ -x " + s0 + " ]; then echo " + s0 + "; fi", 2000, null);
                if (r != null && r.trim().length() > 0) { p = r.trim().split("\\s+")[0]; break; }
            }
            if (p == null) {
                String w = runSh("which su 2>/dev/null", 2000, null);
                if (w != null && w.trim().length() > 0) p = w.trim().split("\\s+")[0];
            }
            // Magisk 的 su 实际入口常见于 PATH 之外，最后兜底直接用裸 su（依赖 PATH）
            if (p == null) p = "su";
            suPath = p;
        }
        String out = runSh(shQuote(p) + " -c " + shQuote("id"), 4000, null);
        if (out == null || out.indexOf("uid=0") < 0) {
            // 该路径不通，清掉缓存下次重新找，同时把原始输出返回给日志
            suPath = null;
        }
        return out == null ? "[su 不可用]" : out;
    }

    /** 原样执行一段 sh 命令（不使用 su），返回 stdout+stderr，超时返回 null。 */
    private static String runSh(String cmd, long timeoutMs, Process[] holder) {
        String full = cmd + " 2>&1";
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", full});
            byte[] out = pump(p, timeoutMs);
            if (out == null) return null;
            return new String(out, "UTF-8");
        } catch (Throwable t) {
            if (p != null) killProcessTree(p);
            L.e("runSh 失败: " + t);
            return null;
        }
    }

    /** 公开执行入口：root 可用自动用 su，否则普通 sh。持短命令锁；v131: 等锁也计入 timeoutMs 总预算。 */
    public static String exec(String cmd, long timeoutMs) {
        if (timeoutMs < 100) timeoutMs = 100;
        final long deadline = System.currentTimeMillis() + timeoutMs;
        boolean locked;
        try {
            locked = CMD_LOCK.tryLock(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return "[超时]";
        }
        if (!locked) return "[超时]"; // 排队已耗尽预算：直接按超时返回，不再执行（避免客户端先超时、服务端还补发一次）
        try {
            long left = deadline - System.currentTimeMillis();
            if (left <= 20) return "[超时]";
            return execRaw(cmd, left, true);
        } finally {
            CMD_LOCK.unlock();
        }
    }

    /**
     * v132: 截图落盘命令入口 —— 只持有截图锁 CAPTURE_LOCK，不占短命令锁 CMD_LOCK。
     * 旧版 doScreenshot 走 Shell.exec("screencap -p 文件")，screencap 跑 1~3 秒期间一直占着 CMD_LOCK，
     * 按键/点击只能干等（表现为遥控端按一下要 3 秒左右电视才反应）。拆到截图锁后与按键互不阻塞。
     */
    public static String execCapture(String cmd, long timeoutMs) {
        if (timeoutMs < 100) timeoutMs = 100;
        final long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (CAPTURE_LOCK) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 20) return "[超时]";
            return execRaw(cmd, left, true);
        }
    }

    // v90: 本地 ADB 引擎（设备自带的 network adb 127.0.0.1:5555）。
    // 无 root 或 /system nosuid 导致 su 无效时，用它拿到 shell 身份执行 input/screencap/am 等。
    private static volatile boolean adbEngine = true;

    public static void setAdbEngine(boolean on) { adbEngine = on; AdbLocal.resetCache(); }

    /** 是否使用本地 ADB 引擎（当前无 root 且 adb 可用）。 */
    public static boolean useAdb() {
        if (!adbEngine) return false;
        if (hasRoot()) return false;
        return AdbLocal.available();
    }

    private static String execRaw(String cmd, long timeoutMs, boolean useRoot) {
        // v90: 本地 ADB 优先（比 root 更通用：nosuid 的盒子 root 无效，adb shell 是 uid 2000 有余权）
        // v126: adbRootCache（adb shell 即 uid=0）时也必须走 AdbLocal，不能走 su（su 提不了权）
        // v134: adbSuCache（本地 su 被拒、adb 通道内 su 可用）时经 AdbLocal 执行 su -c '...'
        if (useRoot && adbEngine && AdbLocal.available()
                && (!hasRoot() || adbRootCache || adbSuCache)) {
            String acmd = adbSuCache ? adbSuWrap(cmd + " 2>&1") : (cmd + " 2>&1");
            String out = AdbLocal.exec(acmd, timeoutMs);
            if (out != null) return out;
            // v131: adbRootCache / adbSuCache 表示本地 su 已实测不可用（setuid 失效或只对 shell 放行）。
            // AdbLocal 失败后再回退本地 su 只会再白等一个 timeoutMs（旧版 9s+9s≈18s，遥控端 5s 早超时报「发送失败」），
            // 还会把 su 的 "[超时]" 包成 "OK [超时]" 假装成功。这里直接如实返回失败。
            if (adbRootCache || adbSuCache) return "[ADB失败]";
        }
        // v131: adbRootCache / v134: adbSuCache 时永远不走本地 su
        boolean su = useRoot && hasRoot() && !adbRootCache && !adbSuCache;
        String inner = su ? (shQuote(suPath == null ? "su" : suPath) + " -c " + shQuote(cmd)) : cmd;
        // 合并 stderr 到 stdout，方便把权限错误显示到界面
        String full = inner + " 2>&1";
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", full});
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
            ended = waitForWithTimeout(p, timeoutMs);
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
     * 带超时的 waitFor。
     *
     * <p>{@code Process.waitFor(long, TimeUnit)} 是 API 26+、{@code Process.destroyForcibly()}
     * 也是 API 26+，而本工具需营业要支持 Android 4.4（API 19）。
     * 在 API 19 上直接调会抛 {@code NoSuchMethodError} 导致所有 shell 命令都失败（房上日志：
     * {@code runSh 失败: java.lang.NoSuchMethodError: java.lang.Process.waitFor}）。
     * 这里用原生的 {@code exitValue()} + 短睡轮询做等价实现。
     */
    private static boolean waitForWithTimeout(Process p, long timeoutMs)
            throws InterruptedException {
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            return p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            try {
                p.exitValue();
                return true;
            } catch (IllegalThreadStateException notYet) {
                if (System.currentTimeMillis() >= deadline) return false;
                Thread.sleep(30);
            }
        }
    }

    /**
     * 强制结束进程树。Runtime.exec 的进程若有 su/sh 子进程，单 p.destroy() 常常杀不干净，
     * 残留进程会继续占着管道导致卡死。API 21+ 用 destroyForcibly，低版本回退 destroy。
     */
    private static void killProcessTree(Process p) {
        if (p == null) return;
        try { p.destroy(); } catch (Throwable ignored) {}
        if (android.os.Build.VERSION.SDK_INT >= 26) {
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
        // v90: 本地 ADB 引擎优先（exec: 通道，二进制安全）
        // v126: adbRootCache 时也走 AdbLocal（su 提不了权）
        // v134: adbSuCache 时经 AdbLocal 执行 su -c '...'
        if (adbEngine && AdbLocal.available()
                && (!hasRoot() || adbRootCache || adbSuCache)) {
            String acmd = adbSuCache ? adbSuWrap(cmd) : cmd;
            byte[] ab = AdbLocal.execBytes(acmd, timeoutMs);
            if (ab != null && ab.length > 0) return ab;
            // v131: adbRootCache / v134: adbSuCache 时本地 su 不可用，不再回退（省掉一个白等的超时）
            if (adbRootCache || adbSuCache) return null;
        }
        boolean su = hasRoot() && !adbRootCache && !adbSuCache;
        String inner = su ? (shQuote(suPath == null ? "su" : suPath) + " -c " + shQuote(cmd)) : cmd;
        String full = inner;
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", full});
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
