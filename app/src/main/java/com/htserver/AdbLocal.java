package com.htserver;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;

/**
 * v90: 本地 ADB 客户端 —— ht-server 自己连 127.0.0.1:5555（设备自带的网络 adb / adbd），
 * 当设备没有 root、且 /system 是 nosuid 导致 setuid su 无效时，用它作为「shell 权限」执行引擎：
 * input keyevent / tap / swipe / screencap / am / pm 等都走 adb shell（shell 用户 uid 2000 有权限）。
 * 协议移植自 htremote 的 AdbProto（CNXN / AUTH / OPEN shell:... / WRTE / CLSE）。
 */
public final class AdbLocal {

    /** ADB 私钥（与 htremote 内置的一致；设备 ro.adb.secure=0 时其实不走签名）。 */
        static final String PRIV_B64 = "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQCrQDLehOSqJ2Vg3ipzFcR2PoXH2B6A484R5A9GHAefHgZV7+Tn7ZlQ4+mQjzKfZiSEcJMFUBGGR5QaSIgr6+YWYNhUTpilcHXVW4ZyGQveizne9q8BYu9KYLnmuEQXc+kVDb/5YnPRNrIP1gOxZwq8SG5FjWZ3zs7phfKu/SXc2mNa1OPwm2wAjCLVvwykn/LHAgEWjayVsiVKuUiw/vCZ86aOhcu+wOQ2qpnxWaZxR9w9N6zY1QnDxXJcN6Vy/K2KodY5U4GUkRl5UJD4zJAMT4+g1Xv53rbzxJ4HeAD5wwomHrq+3LpPjw9CBbF63A9BuCxiBbvaO5vWSgIwNVLRAgMBAAECggEARm2OHh5oTiQKmOZ1bcQXeounCDO1A8vsPUZeE7bGWaWG9IPGz61S/sXkkguaRZzDyuXjSO2Pb3pzicWnnuySwURN44o5U9ym0TqlVbpAO+NlRvGLspXGFIAoJB9G/aAxTPPNLlpTiEimvUWGWkimzR06oIcRC5e1V6u7TUUV87f+qONNXbrQcxchUwUtziAFgBRwtfKgT3R8t7/zvOyG3bQBYspp52B+bDjp4WBxs7OSbnO22u5JI0ux1+C9XuhSHfUAPJ1WBWe5A85/az12wwTRveNRm1ybPKPIwf7pmvlgFGMkSYyl1B3/xx5T3144hE6sG+ohyv63AQ5dDlQ28wKBgQDRghEw+CgRdcZlQRT5T0+nLq9js/vP/cfQPDLOUfiEbmxKL3ajVZdbiUKTuRvSgnnMp6orZh5FY+NieIhtXSmC1/R6cGzj4rYXl9v3l3ZagV0kjF8z3vpjcO9Mg+I3d1BEAc79WymqqMbFzh41JTlnNPm4TYDUbh+oNdrUNSwdPwKBgQDRQMZWUfISdNrGbUZ74IB1nTIjQOyJ2WIxatKGgGYzFW6z4oVVHup1U9cHV6w12SpagXU8H8nkG3M+z0zwXiWjrHzs6BK+SRaPz9dIgDii8qW93Tv2ewpBnTgTqyrNpaiHS2ifl4DSVVnsdt8VqXX1hEqIlzZEOSHfsTHyzhe77wKBgEmxQnLDFvTtRFehSMtYxl+74B1l1ZEXZw0r34MK+is63ARMJaLWHGMqKKzlU4/8LPN7ljOlu8gUloqwcuxk9JD9fRUELokJ2Zr643h3Yj37etO8PFB2ggQwWTvEt/Fimm0RZclgI4vPyfsRwTZYXZSb4aqeOE6AXcpBBzPVcCrpAoGBAKgK0ryDdlkoCoELRG067y6EnLz+6HYTYu24kXR+LJSdg5dmNBkViMfMGoTE/YEI8yBXkmRESweqm7Q3Gdx2XtfAL1q5TEQPwdSf3o1UmycQodWFkx/v0165+UyiSu93N43fGxf+vO8sp9hj5ecpfZc7M/fZJzVGhFN1o10P8LN1AoGALP7d21/q8FAlYCaz0/6DIN2XXPqU8LcJ0oRZGvYIAbR4SazHLKwkDSQTPHlcLdfOaLx7E+gMWQMm3gwql0oomW4nYlLBiq0OQwmVHyo8uhEnJ4Se0NYsQHTTWRIbxI+pCMuapbB2jv7HB0BOsL5eWUcl3mQma57rVfncMpkvh/0=";
    static final byte[] SHA1_DIGESTINFO = hex("3021300906052b0e03021a05000414");
    public static final int PORT = 5555;

    private final Socket sock;
    private final DataInputStream in;
    private final OutputStream out;
    /** v132: 所有写包串行（多通道并发时 OPEN/WRTE/OKAY/CLSE 共用同一 socket 输出流）。 */
    private final Object writeLock = new Object();
    private final java.util.concurrent.atomic.AtomicInteger nextId =
            new java.util.concurrent.atomic.AtomicInteger(1);
    /** v132: 通道表 —— 同一条 ADB 连接上可同时开多个通道（按键/点击 与 截图 互不排队）。 */
    private final java.util.concurrent.ConcurrentHashMap<Integer, Chan> chans =
            new java.util.concurrent.ConcurrentHashMap<Integer, Chan>();
    private volatile boolean dead = false;

    private AdbLocal(Socket s) throws IOException {
        this.sock = s;
        this.in = new DataInputStream(s.getInputStream());
        this.out = s.getOutputStream();
    }

    // ------------------------------------------------------------ 可用性探测（带缓存）

    private static volatile long lastCheck = 0L;
    /** v135: 是否已做过一次完整探测（避免每次 available 都去建连）。 */
    private static volatile boolean everProbed = false;
    private static volatile boolean lastOk = false;

    // v124: 持久连接池（单连接复用）—— 旧实现每条命令都新建 TCP 并重做 RSA 握手，
    // 在 Android 4.4 的 adbd 上是单连接模型，频繁重连会把其它 adb 客户端挤掉，
    // 表现就是「更新 ht-server 后别的设备连不上 adb」+ 「htremote adb 很慢」。
    //
    // v131: 带超时的 ReentrantLock + 严格总预算（deadline）。
    //
    // v132: 根因重做 —— 旧版所有命令共用一把 POOL_LOCK、串行占用同一条 ADB 连接：
    //   截图（screencap -p 经 exec: 通道，慢时 1~3 秒）还在读数据时，按键/点击只能干等锁，
    //   一释放才轮到执行 → 遥控端表现为「有时候按键后电视 3 秒左右才反应」。
    //   现在改为 ADB 协议原生支持的「单连接多通道」：一条 socket 上可以同时开多个 exec: 通道
    //   （adbd 本来就按通道号多路复用，adb shell 与 adb sync 并行也是这个机制），
    //   读线程按通道号把 WRTE/CLSE 分发给各通道的队列，写包用 writeLock 串行。
    //   这样截图占着一条通道时，按键直接用另一条新通道立即执行，不再排队。
    //   连接本身只在「没连接/连接已死」时才短锁内重建（CONN_LOCK，带预算）。
    private static final java.util.concurrent.locks.ReentrantLock CONN_LOCK =
            new java.util.concurrent.locks.ReentrantLock();
    private static volatile AdbLocal shared;
    private static final byte[] EMPTY = new byte[0];

    private boolean alive() {
        try { return !dead && sock != null && sock.isConnected() && !sock.isClosed(); }
        catch (Throwable t) { return false; }
    }

    private static void drop(AdbLocal p) {
        if (p == null) return;
        CONN_LOCK.lock();
        try { if (shared == p) shared = null; } catch (Throwable ignored) {} finally { CONN_LOCK.unlock(); }
        p.shutdown();
    }

    /** 取（或建立）可用连接；建连/握手耗时计入 deadline 预算。 */
    private static AdbLocal acquire(long deadline) {
        AdbLocal p = shared;
        if (p != null && p.alive()) return p;
        long left = deadline - System.currentTimeMillis();
        if (left <= 150) return null;
        boolean locked;
        try {
            locked = CONN_LOCK.tryLock(left, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return null;
        }
        if (!locked) return null;
        try {
            p = shared;
            if (p != null && p.alive()) return p;
            if (p != null) { p.shutdown(); shared = null; }
            left = deadline - System.currentTimeMillis();
            if (left <= 150) return null;
            int to = (int) Math.min(left, 3000); // 握手最多 3s，且不超过剩余预算
            try {
                p = connect(to);
                p.startReader();
                shared = p;
                return p;
            } catch (Throwable t) {
                L.w("ADB 连接失败: " + t);
                return null;
            }
        } finally {
            CONN_LOCK.unlock();
        }
    }

    /** 本地 5555 是否可达（adbd 在监听）。每 10 秒最多探测一次。
     *  v127: 只做轻量 TCP 探测（不握手）——之前改成完整握手超时 600ms，
     *  Android 4.4 盒子握手慢，探测失败 → env.adbLocal=false → 命令报「无可用按键引擎」。
     *  真正握手放到 exec() 里做，并给足超时。 */
    public static boolean available() {
        long t = System.currentTimeMillis();
        if (t - lastCheck < 10000L) return lastOk;
        lastCheck = t;
        // v135: 绝对不要在这里 new Socket().connect() 再 close()。
        //   那样 adbd 还没进 host 模式（未 CNXN 握手）就被断开，内核侧停在 CLOSE_WAIT，
        //   每 10 秒漏一条，实测累积到 526 条把 Android 4.4 老 adbd 的连接队列塞满，
        //   导致外部 adb（termux/proot）一 connect 就 offline、自身 AdbLocal 也超时。
        //   这里只复用已有连接的状态，没有连接就返回上次探测结果（首次为 false，由真正 exec 去建）。
        AdbLocal p = shared;
        if (p != null && p.alive()) { lastOk = true; return true; }
        if (everProbed) return lastOk;
        // v135: 首次探测走一次完整 ADB 握手（CNXN），握手成功后连接直接留作 shared 复用，
        //   绝不 close——裸 connect 后 close 正是 CLOSE_WAIT 泄漏的根源。
        everProbed = true;
        long left = 2500L;
        try {
            AdbLocal q = connect((int) left);
            q.startReader();
            CONN_LOCK.lock();
            try { if (shared == null) shared = q; else q.shutdown(); } finally { CONN_LOCK.unlock(); }
            lastOk = shared != null && shared.alive();
        } catch (Throwable e) {
            lastOk = false;
        }
        return lastOk;
    }

    /** 强制下次重新探测（例如 root 检测「重新检测」时）。 */
    public static void resetCache() {
        lastCheck = 0L; lastOk = false; everProbed = false;
        CONN_LOCK.lock();
        try {
            AdbLocal p = shared;
            shared = null;
            if (p != null) p.shutdown();
        } finally {
            CONN_LOCK.unlock();
        }
    }

    // ------------------------------------------------------------ 连接/握手

    private static AdbLocal connect(int timeoutMs) throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress("127.0.0.1", PORT), timeoutMs);
        s.setSoTimeout(timeoutMs);
        AdbLocal p = new AdbLocal(s);
        p.handshake(timeoutMs);
        // v132: 握手完成后读线程常驻，不能带 SO_TIMEOUT（空闲时会被误判成连接失败）
        s.setSoTimeout(0);
        return p;
    }

    private void handshake(int timeoutMs) throws Exception {
        sendPkt("CNXN", 0x01000000, 65536, "host::\0".getBytes("UTF-8"));
        for (int loop = 0; loop < 16; loop++) {
            String cmd = readCmd();
            int a0 = readInt();
            int a1 = readInt();
            int len = readInt();
            skipChecksumAndMagic();
            byte[] payload = len > 0 ? readN(len) : new byte[0];
            if ("CNXN".equals(cmd)) return;
            if ("AUTH".equals(cmd) && a0 == 1) {
                try {
                    byte[] sig = signToken(payload);
                    sendPkt("AUTH", 2, 0, sig);
                } catch (Throwable t) {
                    sendPkt("AUTH", 3, 0, (pubKeyBytes() + "\0").getBytes("UTF-8"));
                }
            } else if ("CLSE".equals(cmd)) {
                throw new IOException("设备拒绝 ADB 连接");
            } else {
                throw new IOException("握手收到异常包 " + cmd);
            }
        }
        throw new IOException("ADB 握手超时");
    }

    // ------------------------------------------------------------ 命令执行

    /** 执行一条 shell 命令，返回 UTF-8 文本（失败/超时返回 null）。v124: 复用持久连接；v131: 严格总预算。 */
    public static String exec(String cmd, long timeoutMs) {
        byte[] b = run(cmd, timeoutMs);
        if (b == null) return null;
        try {
            return new String(b, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return new String(b);
        }
    }

    /** 执行 exec: 通道（二进制安全，用于 screencap -p）。v124: 复用持久连接；v131: 严格总预算。 */
    public static byte[] execBytes(String cmd, long timeoutMs) {
        return run(cmd, timeoutMs);
    }

    /**
     * v132: 统一执行入口 —— 每次调用在同一条 ADB 连接上开一条独立的 exec: 通道（adbd 原生多路复用），
     * 截图、按键、点击各走各的通道并发执行，不再共用一把锁排队。
     *   - 总耗时不超过 timeoutMs（含建连握手、通道读写）；
     *   - 超时：只关掉本通道（发 CLSE），连接保留给其它通道继续用，不重试；
     *   - 其它异常：连接已死则丢弃重建；只有“复用旧连接 + 本通道没收到任何响应包”才在剩余预算内重试一次；
     *     新连接失败 / 已收到响应后失败都不重试，避免重复注入按键。
     */
    private static byte[] run(String cmd, long timeoutMs) {
        if (timeoutMs < 200) timeoutMs = 200;
        final long deadline = System.currentTimeMillis() + timeoutMs;
        boolean allowRetry = true;
        while (true) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 60) return null;
            AdbLocal before = shared;
            AdbLocal p = acquire(deadline);
            if (p == null) return null;
            boolean fresh = (p != before);
            Chan ch = null;
            final long startAt = System.currentTimeMillis();
            try {
                ch = p.openChannel("exec:" + cmd + "\0");
                byte[] r = p.readChannel(ch, deadline);
                long cost = System.currentTimeMillis() - startAt;
                if (cost > 1200) L.w("ADB 执行偏慢 " + cost + "ms: " + cmd);
                return r;
            } catch (java.net.SocketTimeoutException te) {
                // 超时：只关本通道（发 CLSE 让 adbd 结束该服务），连接保留给其它通道，不重试
                try { p.closeChannel(ch); } catch (Throwable ignored) {}
                L.w("ADB 执行超时 " + (System.currentTimeMillis() - startAt) + "ms（仅关闭本通道，连接保留）: " + cmd);
                return null;
            } catch (Throwable t) {
                boolean noResponse = (ch == null) || !ch.sawAnyPacket;
                try { if (ch != null) p.closeChannel(ch); } catch (Throwable ignored) {}
                if (!p.alive()) drop(p);
                L.w("ADB 执行失败(" + t.getClass().getSimpleName() + (noResponse ? "，无响应" : "，已收到响应") + "): " + cmd);
                // 新连接失败 / 已收到响应后失败：不重试，避免重复执行命令
                if (fresh || !noResponse || !allowRetry) return null;
                allowRetry = false;
                if (deadline - System.currentTimeMillis() <= 200) return null;
            }
        }
    }

    /** v132: 一条 ADB 通道（OPEN / WRTE / OKAY / CLSE），由读线程投递数据块。 */
    private static final class Chan {
        final int id;
        volatile int remoteId = 0;
        volatile boolean sawAnyPacket = false;
        private final java.util.LinkedList<byte[]> queue = new java.util.LinkedList<byte[]>();
        private boolean closed = false;
        private String err = null;

        Chan(int id) { this.id = id; }

        synchronized boolean drained() { return queue.isEmpty() && closed; }

        synchronized void offer(byte[] chunk) {
            if (closed) return;
            queue.add(chunk);
            notifyAll();
        }

        synchronized void finish(String reason) {
            if (closed) return;
            closed = true;
            err = reason;
            notifyAll();
        }

        /** 取下一块数据；返回 null 表示设备已正常 CLSE（命令结束）。 */
        synchronized byte[] take(long deadline) throws Exception {
            while (queue.isEmpty()) {
                if (closed) {
                    if (err != null) throw new IOException(err);
                    return null;
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) throw new java.net.SocketTimeoutException("exec 超时");
                wait(Math.min(left, 200));
            }
            return queue.removeFirst();
        }
    }

    private Chan openChannel(String svc) throws IOException {
        if (!alive()) throw new IOException("ADB 连接已断开");
        int id = nextId.getAndIncrement();
        if (id <= 0) { nextId.set(2); id = 1; }
        Chan ch = new Chan(id);
        chans.put(id, ch);
        try {
            sendPkt("OPEN", id, 0, svc.getBytes("UTF-8"));
        } catch (IOException e) {
            chans.remove(id);
            ch.finish(e.toString());
            dead = true;
            try { sock.close(); } catch (Throwable ignored) {}
            throw e;
        }
        return ch;
    }

    private byte[] readChannel(Chan ch, long deadline) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        while (true) {
            if (System.currentTimeMillis() >= deadline && !ch.drained()) {
                throw new java.net.SocketTimeoutException("exec 超时");
            }
            byte[] chunk = ch.take(deadline);
            if (chunk == null) break;
            bos.write(chunk);
        }
        chans.remove(ch.id);
        return bos.toByteArray();
    }

    private void closeChannel(Chan ch) {
        if (ch == null) return;
        chans.remove(ch.id);
        ch.finish(null);
        try { sendPkt("CLSE", ch.id, ch.remoteId, EMPTY); } catch (Throwable ignored) {}
    }

    /** v132: 常驻读线程 —— 所有包都在这里读，再按通道号 (arg1 = 本端 localId) 分发给对应通道。 */
    private void startReader() {
        Thread t = new Thread(new Runnable() {
            @Override public void run() { readerLoop(); }
        }, "adb-local-reader");
        t.setDaemon(true);
        t.start();
    }

    private void readerLoop() {
        String reason = "连接关闭";
        try {
            while (true) {
                String cmd = readCmd();
                int a0 = readInt();
                int a1 = readInt();
                int len = readInt();
                skipChecksumAndMagic();
                if (len < 0 || len > 16 * 1024 * 1024) throw new IOException("包长度异常 " + len);
                byte[] payload = len > 0 ? readN(len) : EMPTY;
                if ("WRTE".equals(cmd)) {
                    Chan ch = chans.get(a1);
                    if (ch != null) {
                        ch.remoteId = a0;
                        ch.sawAnyPacket = true;
                    }
                    // 必须先 ACK（ADB 流控：设备收到 OKAY 才会继续发下一块）
                    sendPkt("OKAY", a1, a0, EMPTY);
                    if (ch != null) ch.offer(payload);
                } else if ("OKAY".equals(cmd)) {
                    Chan ch = chans.get(a1);
                    if (ch != null) { ch.remoteId = a0; ch.sawAnyPacket = true; }
                } else if ("CLSE".equals(cmd)) {
                    Chan ch = chans.get(a1);
                    if (ch != null) {
                        ch.remoteId = a0;
                        ch.sawAnyPacket = true;
                        sendPkt("CLSE", a1, a0, EMPTY);
                        ch.finish(null);
                    }
                }
                // 握手之后不应再出现 AUTH/CNXN 等，直接忽略
            }
        } catch (Throwable t) {
            reason = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : " " + t.getMessage());
        }
        dead = true;
        String why = "ADB 连接断开(" + reason + ")";
        if (!chans.isEmpty()) {
            for (Chan c : chans.values()) c.finish(why);
            chans.clear();
        }
        try { sock.close(); } catch (Throwable ignored) {}
    }

    private void shutdown() {
        dead = true;
        // v135: 先 shutdownOutput 发 FIN 让 adbd 正常结束，再 close。
        //   直接 close() 在 adbd 尚未处理完时会让本端停在 CLOSE_WAIT 累积泄漏。
        try { sock.shutdownOutput(); } catch (Throwable ignored) {}
        try { sock.close(); } catch (Throwable ignored) {}
        if (!chans.isEmpty()) {
            for (Chan c : chans.values()) c.finish("ADB 连接已关闭");
            chans.clear();
        }
    }

    public void close() { shutdown(); }

    // ------------------------------------------------------------ 包读写

    private void sendPkt(String cmd, int a0, int a1, byte[] payload) throws IOException {
        if (payload == null) payload = new byte[0];
        ByteBuffer bb = ByteBuffer.allocate(24 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.put(cmd.getBytes("UTF-8"), 0, 4);
        bb.putInt(a0);
        bb.putInt(a1);
        bb.putInt(payload.length);
        bb.putInt(checksum(payload));
        int m = 0;
        byte[] c = cmd.getBytes("UTF-8");
        for (int i = 0; i < 4; i++) m = (m << 8) | (255 - (c[i] & 0xff));
        bb.putInt(m);
        bb.put(payload);
        byte[] pkt = bb.array();
        synchronized (writeLock) {   // v132: 多通道并发写同一条 socket 时串行化整包
            out.write(pkt);
            out.flush();
        }
    }

    private String readCmd() throws IOException {
        return new String(readN(4), "UTF-8");
    }

    private int readInt() throws IOException {
        byte[] b = readN(4);
        return (b[0] & 0xff) | ((b[1] & 0xff) << 8) | ((b[2] & 0xff) << 16) | ((b[3] & 0xff) << 24);
    }

    private void skipChecksumAndMagic() throws IOException {
        skipN(8);
    }

    private byte[] readN(int n) throws IOException {
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    private void skipN(int n) throws IOException {
        long left = n;
        while (left > 0) {
            int s = (int) Math.min(left, 8192);
            int skipped = in.skipBytes(s);
            if (skipped <= 0) { in.readFully(new byte[s]); skipped = s; }
            left -= skipped;
        }
    }

    private static int checksum(byte[] p) {
        int sum = 0;
        for (int i = 0; i < p.length; i += 4) {
            int v = (p[i] & 0xff);
            if (i + 1 < p.length) v |= (p[i + 1] & 0xff) << 8;
            if (i + 2 < p.length) v |= (p[i + 2] & 0xff) << 16;
            if (i + 3 < p.length) v |= (p[i + 3] & 0xff) << 24;
            sum += v;
        }
        return sum;
    }

    // ------------------------------------------------------------ 认证签名

    private static String pubKeyBytes() {
        return "QAAAAM+5uTPRUjUwAkrWmzvauwViLLhBD9x6sQVCD49Puty+uh4mCsP5AHgHnsTztt75e9Wgj08MkMz4kFB5GZGUgVM51qGKrfxypTdccsXDCdXYrDc93Edxplnxmao25MC+y4WOpvOZ8P6wSLlKJbKVrI0WAQLH8p+kDL/VIowAbJvw49RaY9rcJf2u8oXpzs53Zo1Fbki8CmexA9YPsjbRc2L5vw0V6XMXRLjmuWBK72IBr/beOYveCxlyhlvVdXClmE5U2GAW5usriEgalEeGEVAFk3CEJGafMo+Q6eNQme3n5O9VBh6fBxxGD+QRzuOAHtjHhT52xBVzKt5gZSeq5ITeMkCrdQnZkYEGSdREdNWYd8ja4qbwvH4zthHNrPFO6JsfhZ5QZYbmNFGuoTkYvxfROkPtl5xwXJHgTX3ZPMDZq9dc6agCtdvnPdFOV+zmzjNsE2OHwfuUFUsk+2NsUn5SUJ4p0hp3JRrhcKH4lJ6tXNZra3lqG2t6Dv4qiNWFvCC9rMwyhfjRAsx7Jz1RRY3Ii3Vh0pGf4+jFPSkIYCqIfEfhzh+SQIrmYg5gktaNbYUBjqxchU2TDCUVXEvvYphI7i/MAlkK5XWTNJaCcsIlp/c7vMrBjkvdJU2S0hqeZigvrdx9p+l6MhRpT1zAx5EK2X1x7yum6trWLIVW1j4n09oLqwEAAQA=";
    }

    private static byte[] signToken(byte[] token) throws Exception {
        if (token.length != 20) throw new IOException("ADB token 长度异常(" + token.length + ")");
        byte[] key = android.util.Base64.decode(PRIV_B64, android.util.Base64.DEFAULT);
        KeyFactory kf = KeyFactory.getInstance("RSA");
        RSAPrivateKey k = (RSAPrivateKey) kf.generatePrivate(new PKCS8EncodedKeySpec(key));
        BigInteger n = k.getModulus();
        BigInteger d = k.getPrivateExponent();
        int ks = 256;
        byte[] di = new byte[SHA1_DIGESTINFO.length + token.length];
        System.arraycopy(SHA1_DIGESTINFO, 0, di, 0, SHA1_DIGESTINFO.length);
        System.arraycopy(token, 0, di, SHA1_DIGESTINFO.length, token.length);
        byte[] em = new byte[ks];
        em[0] = 0;
        em[1] = 1;
        for (int i = 2; i < ks - 1 - di.length; i++) em[i] = (byte) 0xff;
        em[ks - 1 - di.length] = 0;
        System.arraycopy(di, 0, em, ks - di.length, di.length);
        BigInteger m = new BigInteger(1, em);
        byte[] raw = m.modPow(d, n).toByteArray();
        byte[] o = new byte[ks];
        int copyLen = Math.min(raw.length, ks);
        System.arraycopy(raw, raw.length - copyLen, o, ks - copyLen, copyLen);
        return o;
    }

    private static byte[] hex(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
}
