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
    private int localId = 1;

    private AdbLocal(Socket s) throws IOException {
        this.sock = s;
        this.in = new DataInputStream(s.getInputStream());
        this.out = s.getOutputStream();
    }

    // ------------------------------------------------------------ 可用性探测（带缓存）

    private static volatile long lastCheck = 0L;
    private static volatile boolean lastOk = false;

    // v124: 持久连接池（单连接复用）—— 旧实现每条命令都新建 TCP 并重做 RSA 握手，
    // 在 Android 4.4 的 adbd 上是单连接模型，频繁重连会把其它 adb 客户端挤掉，
    // 表现就是「更新 ht-server 后别的设备连不上 adb」+ 「htremote adb 很慢」。
    //
    // v131: 改用带超时的 ReentrantLock + 严格总预算（deadline）：
    //   - 旧版 synchronized(POOL_LOCK) 无超时：截图/长命令占着连接时，按键只能干等；
    //   - 旧版失败后无条件重试 2 次、每次都给满 timeoutMs：一次卡顿最坏 2×9s=18s，
    //     远超遥控端 5s 的 HTTP 读超时；而且超时重试可能把按键注入两次。
    //   现在：等待锁计入预算；超时立即放弃（不重试）；只有“复用的旧连接失效且没收到任何响应”才重连试一次。
    private static final java.util.concurrent.locks.ReentrantLock POOL_LOCK =
            new java.util.concurrent.locks.ReentrantLock();
    private static volatile AdbLocal shared;
    /** 本次 runChannel 是否已收到过设备的响应包（用于区分“陈旧连接”与“已送达”）。 */
    private volatile boolean sawPacket = false;

    private boolean alive() {
        try { return sock != null && sock.isConnected() && !sock.isClosed(); }
        catch (Throwable t) { return false; }
    }

    private static void drop(AdbLocal p) {
        if (p == null) return;
        try { if (shared == p) shared = null; } catch (Throwable ignored) {}
        p.close();
    }

    /** 取（或建立）一条可复用的连接。调用方必须持有 POOL_LOCK。 */
    private static AdbLocal ensure(int timeoutMs) {
        if (shared != null && shared.alive()) return shared;
        shared = null;
        try {
            shared = connect(timeoutMs);
        } catch (Throwable t) {
            shared = null;
        }
        return shared;
    }

    /** 本地 5555 是否可达（adbd 在监听）。每 10 秒最多探测一次。
     *  v127: 只做轻量 TCP 探测（不握手）——之前改成完整握手超时 600ms，
     *  Android 4.4 盒子握手慢，探测失败 → env.adbLocal=false → 命令报「无可用按键引擎」。
     *  真正握手放到 exec() 里做，并给足超时。 */
    public static boolean available() {
        long t = System.currentTimeMillis();
        if (t - lastCheck < 10000L) return lastOk;
        lastCheck = t;
        if (shared != null && shared.alive()) { lastOk = true; return true; }
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", PORT), 1200);
            lastOk = true;
        } catch (Throwable e) {
            lastOk = false;
        } finally {
            if (s != null) try { s.close(); } catch (Throwable ignored) {}
        }
        return lastOk;
    }

    /** 强制下次重新探测（例如 root 检测「重新检测」时）。 */
    public static void resetCache() {
        lastCheck = 0L; lastOk = false;
        POOL_LOCK.lock();
        try { drop(shared); shared = null; } finally { POOL_LOCK.unlock(); }
    }

    // ------------------------------------------------------------ 连接/握手

    private static AdbLocal connect(int timeoutMs) throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress("127.0.0.1", PORT), timeoutMs);
        s.setSoTimeout(timeoutMs);
        AdbLocal p = new AdbLocal(s);
        p.handshake(timeoutMs);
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
     * v131: 统一执行入口 —— 总耗时不超过 timeoutMs（含等待连接池、建连握手、通道读写）。
     *   - 拿不到连接池（被别的长命令占用）且超预算 → 直接返回 null，不让调用方无限排队；
     *   - SocketTimeoutException：不重试（命令可能已送达/卡住，重试=耗时翻倍 + 重复注入），丢弃连接让下一条用新连接；
     *   - 其它异常：只有“复用旧连接 + 本次没收到任何响应包”才在剩余预算内重连试一次。
     */
    private static byte[] run(String cmd, long timeoutMs) {
        if (timeoutMs < 200) timeoutMs = 200;
        final long deadline = System.currentTimeMillis() + timeoutMs;
        boolean locked;
        try {
            locked = POOL_LOCK.tryLock(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return null;
        }
        if (!locked) return null;
        try {
            boolean reused = shared != null && shared.alive();
            for (int attempt = 0; attempt < 2; attempt++) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 80) return null;
                AdbLocal p;
                boolean fresh = false;
                if (shared != null && shared.alive()) {
                    p = shared;
                } else {
                    shared = null;
                    p = ensure((int) Math.min(left, 3000)); // 握手最多 3s，且不超过剩余预算
                    fresh = true;
                    if (p == null) return null;
                }
                left = deadline - System.currentTimeMillis();
                if (left <= 50) {
                    if (fresh) drop(p);
                    return null;
                }
                final long startAt = System.currentTimeMillis();
                try {
                    byte[] r = p.runChannel("exec:" + cmd + "\0", deadline);
                    long cost = System.currentTimeMillis() - startAt;
                    if (cost > 1200) L.w("ADB 执行偏慢 " + cost + "ms: " + cmd);
                    return r;
                } catch (java.net.SocketTimeoutException te) {
                    // 超时：不重试。丢掉连接，下一条命令重新握手拿干净连接（“一快一慢交替”就是在这恢复的）
                    drop(p);
                    L.w("ADB 执行超时 " + (System.currentTimeMillis() - startAt) + "ms（已丢弃连接，下一条重建）: " + cmd);
                    return null;
                } catch (Throwable t) {
                    boolean noResponse = !p.sawPacket;
                    drop(p);
                    L.w("ADB 执行失败(" + t.getClass().getSimpleName() + (noResponse ? "，无响应" : "，已收到响应") + "): " + cmd);
                    // 新连接失败 / 已经收到过响应后失败：不重试，避免重复执行命令
                    if (fresh || !reused || !noResponse) return null;
                    reused = false; // 第二轮是新连接，再失败就直接返回
                }
            }
            return null;
        } finally {
            POOL_LOCK.unlock();
        }
    }

    private byte[] runChannel(String svc, long deadline) throws Exception {
        int myId = localId++;
        sawPacket = false;
        sendPkt("OPEN", myId, 0, svc.getBytes("UTF-8"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        while (true) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) throw new java.net.SocketTimeoutException("exec 超时");
            sock.setSoTimeout((int) Math.min(Integer.MAX_VALUE, left));
            String cmd = readCmd();
            sawPacket = true;
            int a0 = readInt();
            int a1 = readInt();
            int len = readInt();
            skipChecksumAndMagic();
            if ("OKAY".equals(cmd)) {
                if (len > 0) skipN(len);
            } else if ("WRTE".equals(cmd)) {
                byte[] p = len > 0 ? readN(len) : new byte[0];
                bos.write(p);
                sendPkt("OKAY", a1, a0, new byte[0]);
            } else if ("CLSE".equals(cmd)) {
                if (len > 0) skipN(len);
                sendPkt("CLSE", a1, a0, new byte[0]);
                break;
            } else {
                if (len > 0) skipN(len);
            }
        }
        return bos.toByteArray();
    }

    public void close() {
        try { sock.close(); } catch (Throwable ignored) {}
    }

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
        out.write(bb.array());
        out.flush();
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
