package com.htserver;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DLNA / UPnP 投屏接收端（DMR, Digital Media Renderer）。
 *
 * <p>能力范围：
 * <ul>
 *   <li>SSDP 发现：响应 M-SEARCH，让手机/电脑的「投屏 / 播放到」列表出现本机；</li>
 *   <li>设备描述：/description.xml 与三个 SCPD（AVTransport / RenderingControl / ConnectionManager）；</li>
 *   <li>AVTransport：SetAVTransportURI 拿到对方推来的网络地址后，立刻用
 *       {@link ExternalIme#play(Context, String)} 交给外部播放器打开
 *       （默认 MX Player，可在 App 内「广播 输入法/播放器」改成任意播放器）；</li>
 *   <li>RenderingControl：音量加减 / 静音；</li>
 *   <li>动作分发：Play / Pause / Stop / Seek / 音量 全部转投到当前活动 MediaSession
 *       （即 MX Player、OK影视 等），本服务不接管播放。</li>
 * </ul>
 *
 * <p>设计要点：只做「接收地址 + 转交播放器」，不内嵌解封装/解码器，
 * 所以播放器能播的格式都能投；换播放器只改 Intent 配置，不动本文件。
 */
public final class DmServer {

    private static final String SSDP_ADDR = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final String DEVICE_TYPE = "urn:schemas-upnp-org:device:MediaRenderer:1";
    private static final String AVT_TYPE = "urn:schemas-upnp-org:service:AVTransport:1";
    private static final String RCS_TYPE = "urn:schemas-upnp-org:service:RenderingControl:1";
    private static final String CMS_TYPE = "urn:schemas-upnp-org:service:ConnectionManager:1";

    private final Context ctx;
    private final int port;
    private final String uuid;
    private final String friendly;
    private final String model;

    private volatile boolean running = false;
    private volatile String localIp = null;

    private MulticastSocket ssdpSock;
    private ServerSocket httpSock;
    private Thread ssdpThread;
    private Thread httpThread;
    private WifiManager.MulticastLock mcastLock;

    /* -------- 渲染状态（供 GetTransportInfo / GetVolume 回读） -------- */
    private volatile String curUri = "";
    private volatile String curMeta = "";
    private volatile String transport = "STOPPED";
    private volatile int volume = 60;
    private volatile boolean muted = false;
    private volatile String lastErr = "";
    private volatile long playSeq = 0L;
    private volatile long durationSec = 0L;
    private volatile long seekBaseSec = 0L;
    private volatile long seekBaseAt = 0L;

    /** GENA 事件订阅：{SID, CALLBACK, SEQ}。 */
    private final List<String[]> subs = Collections.synchronizedList(new ArrayList<String[]>());

    private static final Pattern TAG = Pattern.compile("<([A-Za-z0-9_:]+)>([^<]*)</\\1>");

    public DmServer(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.port = Prefs.dlnaPort(this.ctx);
        // UPnP 规范：UDN / ST / USN 一律必须是 "uuid:" 前缀的 128 位 UUID 形式。
        // 少这个前缀的话，控制端拉到 description.xml 后比对 UDN 与 SSDP 里的 USN 失败，
        // 会直接把设备丢掉 —— 表现为「SSDP 有响应但投屏列表里始终找不到设备」。
        String u = Prefs.dlnaUuid(this.ctx);
        if (u == null) u = "";
        u = u.trim();
        if (u.startsWith("uuid:")) u = u.substring(5).trim();
        if (u.length() == 0) u = UUID.randomUUID().toString();
        Prefs.setDlnaUuid(this.ctx, u);
        this.uuid = "uuid:" + u;
        String name = Prefs.dlnaName(this.ctx);
        if (name == null || name.trim().length() == 0) name = "ht-server 投屏";
        this.friendly = name;
        this.model = "ht-server DMR";
    }

    public int port() { return port; }

    public boolean isAlive() { return running; }

    public String ip() { return localIp; }

    public String lastError() { return lastErr; }

    /* =================================================================
     * 启动 / 停止
     * ================================================================= */

    public synchronized void start() {
        if (running) return;
        localIp = findLocalIp();
        if (localIp == null) {
            L.w("DLNA 启动中止：没有可用的局域网 IPv4 地址");
            return;
        }
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                mcastLock = wm.createMulticastLock("ht-dlna");
                mcastLock.setReferenceCounted(false);
                mcastLock.acquire();
            }
        } catch (Throwable t) {
            L.w("DLNA MulticastLock 获取失败: " + t);
        }
        try {
            httpSock = new ServerSocket(port);
        } catch (IOException e) {
            L.e("DLNA HTTP 端口 " + port + " 启动失败: " + e);
            releaseLock();
            return;
        }
        running = true;
        ssdpThread = new Thread(new Runnable() {
            public void run() { ssdpLoop(); }
        }, "ht-dlna-ssdp");
        ssdpThread.start();
        httpThread = new Thread(new Runnable() {
            public void run() { httpLoop(); }
        }, "ht-dlna-http");
        httpThread.start();
        L.i("DLNA 投屏接收已启动: http://" + localIp + ":" + port + "/description.xml");
        L.i("DLNA 设备名: " + friendly + " （UDN " + uuid + "）");
        L.i("DLNA 收到地址后交给: " + playerLabel());
    }

    public synchronized void stop() {
        running = false;
        closeQuietly(httpSock);
        httpSock = null;
        if (ssdpSock != null) {
            try { ssdpSock.close(); } catch (Throwable ignored) {}
            ssdpSock = null;
        }
        releaseLock();
        subs.clear();
        L.i("DLNA 投屏接收已停止");
    }

    private void releaseLock() {
        try {
            if (mcastLock != null && mcastLock.isHeld()) mcastLock.release();
        } catch (Throwable ignored) {}
        mcastLock = null;
    }

    private static void closeQuietly(java.io.Closeable c) {
        try { if (c != null) c.close(); } catch (Throwable ignored) {}
    }

    /* =================================================================
     * 网络辅助
     * ================================================================= */

    /** 找一个非回环的局域网 IPv4；优先 wlan 网卡。 */
    private String findLocalIp() {
        String best = null;
        try {
            Enumeration<java.net.NetworkInterface> nifs = java.net.NetworkInterface.getNetworkInterfaces();
            while (nifs.hasMoreElements()) {
                java.net.NetworkInterface nif = nifs.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback()) continue;
                String nm = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.US);
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        if (ip == null || ip.length() == 0) continue;
                        if (nm.startsWith("wlan") || nm.startsWith("eth")) return ip;
                        if (best == null) best = ip;
                    }
                }
            }
        } catch (Throwable t) {
            L.w("DLNA 枚举网卡失败: " + t);
        }
        return best;
    }

    private String playerLabel() {
        String cfg = Prefs.playerIntentCfg(ctx);
        if (cfg == null || cfg.trim().length() == 0) cfg = ExternalIme.DEFAULT_PLAYER_CFG;
        String pkg = "";
        for (String line : cfg.split("\n")) {
            String s = line == null ? "" : line.trim();
            if (s.toLowerCase(Locale.US).startsWith("pkg|")) {
                pkg = s.substring(4).trim();
                break;
            }
        }
        return pkg.length() > 0 ? pkg : "系统默认播放器";
    }

    /* =================================================================
     * SSDP 发现
     * ================================================================= */

    private void ssdpLoop() {
        try {
            ssdpSock = new MulticastSocket(SSDP_PORT);
            ssdpSock.setReuseAddress(true);
            ssdpSock.setTimeToLive(4);
            InetSocketAddress group = new InetSocketAddress(InetAddress.getByName(SSDP_ADDR), SSDP_PORT);
            try {
                ssdpSock.joinGroup(group, null);
            } catch (Throwable t) {
                ssdpSock.joinGroup(group.getAddress());
            }
            ssdpSock.setSoTimeout(3000);
            byte[] buf = new byte[2048];
            long lastNotify = 0L;
            L.i("DLNA SSDP 监听已就绪（" + SSDP_ADDR + ":" + SSDP_PORT + "）");
            while (running) {
                long now = System.currentTimeMillis();
                if (now - lastNotify > 30000L) {
                    sendNotify(false);
                    lastNotify = now;
                }
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                try {
                    ssdpSock.receive(pkt);
                } catch (java.net.SocketTimeoutException te) {
                    continue;
                } catch (Throwable te) {
                    if (!running) break;
                    continue;
                }
                String msg;
                try {
                    msg = new String(pkt.getData(), 0, pkt.getLength(), "UTF-8");
                } catch (Throwable t) {
                    continue;
                }
                if (msg == null) continue;
                String up = msg.toUpperCase(Locale.US);
                boolean search = up.startsWith("M-SEARCH");
                boolean ourType = up.contains("SSDP:ALL")
                        || up.contains("UPNP:ROOTDEVICE")
                        || up.contains(DEVICE_TYPE.toUpperCase(Locale.US))
                        || up.contains(AVT_TYPE.toUpperCase(Locale.US))
                        || up.contains(RCS_TYPE.toUpperCase(Locale.US))
                        || up.contains(CMS_TYPE.toUpperCase(Locale.US));
                if (search && ourType) {
                    sendSearchResponse(pkt);
                }
            }
        } catch (Throwable t) {
            if (running) L.e("DLNA SSDP 循环异常: " + t);
        }
    }

    private void sendSearchResponse(DatagramPacket req) {
        try {
            int mx = 1;
            String txt = new String(req.getData(), 0, req.getLength(), "UTF-8").toUpperCase(Locale.US);
            int i = txt.indexOf("MX:");
            if (i >= 0) {
                int j = i + 3;
                StringBuilder sb = new StringBuilder();
                while (j < txt.length() && sb.length() < 3) {
                    char c = txt.charAt(j);
                    if (c < '0' || c > '9') break;
                    sb.append(c);
                    j++;
                }
                if (sb.length() > 0) mx = Math.max(1, Math.min(3, Integer.parseInt(sb.toString())));
            }
            try { Thread.sleep((long) (Math.random() * mx * 400)); } catch (Throwable ignored) {}
            String[] sts = { "upnp:rootdevice",
                    uuid,
                    DEVICE_TYPE,
                    AVT_TYPE,
                    RCS_TYPE,
                    CMS_TYPE };
            for (String st : sts) {
                // UPnP 规范：USN = ST（当 ST 本身是 uuid 时）或 UDN::ST
                String usn = st.startsWith("uuid:") ? st : (uuid + "::" + st);
                String resp = "HTTP/1.1 200 OK\r\n"
                        + "CACHE-CONTROL: max-age=1800\r\n"
                        + "DATE: " + httpDate() + "\r\n"
                        + "EXT:\r\n"
                        + "LOCATION: " + descUrl() + "\r\n"
                        + "SERVER: Android/9.1 UPnP/1.0 ht-server/1.0\r\n"
                        + "ST: " + st + "\r\n"
                        + "USN: " + usn + "\r\n"
                        + "BOOTID.UPNP.ORG: 1\r\n"
                        + "CONFIGID.UPNP.ORG: 1\r\n"
                        + "\r\n";
                byte[] b = resp.getBytes("UTF-8");
                DatagramPacket out = new DatagramPacket(b, b.length, req.getAddress(), req.getPort());
                if (ssdpSock != null) ssdpSock.send(out);
            }
            L.i("DLNA 已响应 M-SEARCH: " + req.getAddress().getHostAddress());
        } catch (Throwable t) {
            L.w("DLNA M-SEARCH 响应失败: " + t);
        }
    }

    private void sendNotify(boolean byebye) {
        try {
            if (ssdpSock == null) return;
            String[] nts = { "upnp:rootdevice", DEVICE_TYPE, AVT_TYPE, RCS_TYPE, CMS_TYPE };
            for (String nt : nts) {
                String usn = uuid + "::" + nt;
                StringBuilder sb = new StringBuilder();
                sb.append("NOTIFY * HTTP/1.1\r\n");
                sb.append("HOST: ").append(SSDP_ADDR).append(':').append(SSDP_PORT).append("\r\n");
                if (byebye) {
                    sb.append("NT: ").append(nt).append("\r\n");
                    sb.append("NTS: ssdp:byebye\r\n");
                    sb.append("USN: ").append(usn).append("\r\n");
                } else {
                    sb.append("CACHE-CONTROL: max-age=1800\r\n");
                    sb.append("LOCATION: ").append(descUrl()).append("\r\n");
                    sb.append("NT: ").append(nt).append("\r\n");
                    sb.append("NTS: ssdp:alive\r\n");
                    sb.append("SERVER: Android/9.1 UPnP/1.0 ht-server/1.0\r\n");
                    sb.append("USN: ").append(usn).append("\r\n");
                    sb.append("BOOTID.UPNP.ORG: 1\r\n");
                    sb.append("CONFIGID.UPNP.ORG: 1\r\n");
                }
                sb.append("\r\n");
                byte[] b = sb.toString().getBytes("UTF-8");
                InetAddress grp = InetAddress.getByName(SSDP_ADDR);
                DatagramPacket out = new DatagramPacket(b, b.length, grp, SSDP_PORT);
                ssdpSock.send(out);
            }
        } catch (Throwable t) {
            if (!byebye) L.w("DLNA NOTIFY 发送失败: " + t);
        }
    }

    private String descUrl() {
        String ip = localIp;
        if (ip == null) ip = findLocalIp();
        return "http://" + ip + ":" + port + "/description.xml";
    }

    /** SSDP/HTTP 用的 RFC 1123 日期；部分控制端（如 Windows WMP）缺 DATE 头会判为无效响应。 */
    private static String httpDate() {
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                    "EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("GMT"));
            return f.format(new java.util.Date());
        } catch (Throwable t) {
            return "Thu, 01 Jan 1970 00:00:00 GMT";
        }
    }

    /* =================================================================
     * HTTP：描述 + SOAP 控制 + GENA 订阅
     * ================================================================= */

    private void httpLoop() {
        while (running) {
            Socket s = null;
            try {
                s = httpSock.accept();
            } catch (Throwable t) {
                if (!running) break;
                continue;
            }
            final Socket fs = s;
            new Thread(new Runnable() {
                public void run() { serve(fs); }
            }, "ht-dlna-req").start();
        }
    }

    private void serve(Socket s) {
        InputStream in = null;
        OutputStream out = null;
        try {
            s.setSoTimeout(8000);
            in = s.getInputStream();
            out = s.getOutputStream();
            String reqLine = readLine(in);
            if (reqLine == null || reqLine.length() == 0) return;
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0].toUpperCase(Locale.US) : "GET";
            String path = parts.length > 1 ? parts[1] : "/";
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);

            Map<String, String> headers = new HashMap<String, String>();
            String line;
            int contentLength = 0;
            String soapAction = "";
            while ((line = readLine(in)) != null && line.length() > 0) {
                int c = line.indexOf(':');
                if (c <= 0) continue;
                String k = line.substring(0, c).trim().toLowerCase(Locale.US);
                String v = line.substring(c + 1).trim();
                headers.put(k, v);
                if ("content-length".equals(k)) {
                    try { contentLength = Integer.parseInt(v); } catch (Throwable ignored) {}
                }
                if ("soapaction".equals(k)) soapAction = v;
            }
            String body = "";
            if (contentLength > 0 && contentLength < 262144) {
                byte[] b = new byte[contentLength];
                int got = 0;
                while (got < contentLength) {
                    int n = in.read(b, got, contentLength - got);
                    if (n <= 0) break;
                    got += n;
                }
                body = new String(b, 0, got, "UTF-8");
            }

            String resp;
            String host = headers.get("host");
            if ("/description.xml".equals(path) || "/rootDesc.xml".equals(path)) {
                resp = xmlResponse(deviceDescription(host));
            } else if ("/AVTransport.xml".equals(path)) {
                resp = xmlResponse(scpd(AVT_TYPE, AVT_ACTIONS));
            } else if ("/RenderingControl.xml".equals(path)) {
                resp = xmlResponse(scpd(RCS_TYPE, RCS_ACTIONS));
            } else if ("/ConnectionManager.xml".equals(path)) {
                resp = xmlResponse(scpd(CMS_TYPE, CMS_ACTIONS));
            } else if (path.startsWith("/control/")) {
                resp = soapResponse(path, soapAction, body);
            } else if (path.startsWith("/event/")) {
                resp = handleEvent(method, path, headers);
            } else {
                resp = httpResponse(404, "text/plain", "not found");
            }
            out.write(resp.getBytes("UTF-8"));
            out.flush();
        } catch (Throwable t) {
            // 客户端断开是常态（控制端常常立刻关连接），不刷错误日志
        } finally {
            closeQuietly(in);
            closeQuietly(out);
            closeQuietly(s);
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c == '\r') continue;
            bo.write(c);
            if (bo.size() > 8192) break;
        }
        if (c < 0 && bo.size() == 0) return null;
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static String xmlResponse(String xml) {
        return httpResponse(200, "text/xml; charset=\"utf-8\"", xml);
    }

    private static String httpResponse(int code, String ctype, String body) {
        String reason = code == 200 ? "OK" : (code == 404 ? "Not Found" : "Error");
        byte[] b = body == null ? new byte[0] : body.getBytes();
        return "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: " + ctype + "\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Connection: close\r\n"
                + "EXT:\r\n"
                + "Server: Android/ht-server UPnP/1.0 DMR/1.0\r\n"
                + "\r\n" + (body == null ? "" : body);
    }

    /* =================================================================
     * SOAP 控制
     * ================================================================= */

    private String soapResponse(String path, String soapAction, String body) {
        String svc = path.contains("AVTransport") ? "AVTransport"
                : (path.contains("RenderingControl") ? "RenderingControl" : "ConnectionManager");
        String action = actionOf(soapAction, body);
        if (action.length() == 0) {
            L.w("DLNA 收到无法识别动作的 SOAP: " + soapAction);
            return soapFault(401, "Invalid Action");
        }
        L.i("DLNA 控制动作: " + svc + " / " + action);
        if ("AVTransport".equals(svc)) return avTransport(action, body);
        if ("RenderingControl".equals(svc)) return renderingControl(action, body);
        return connectionManager(action);
    }

    private static String actionOf(String soapAction, String body) {
        String a = soapAction == null ? "" : soapAction.replace("\"", "").trim();
        int h = a.indexOf('#');
        if (h >= 0 && h + 1 < a.length()) return a.substring(h + 1).trim();
        // 部分控制端不带 SOAPACTION，改从 XML 里取
        Matcher m = Pattern.compile("<u:([A-Za-z]+)[ >]").matcher(body == null ? "" : body);
        if (m.find()) return m.group(1);
        return "";
    }

    private static String tag(String xml, String name) {
        if (xml == null) return "";
        Matcher m = Pattern.compile("<" + Pattern.quote(name) + "[^>]*>([^<]*)</" + Pattern.quote(name) + ">").matcher(xml);
        if (m.find()) return m.group(1);
        return "";
    }

    private static String unescape(String s) {
        if (s == null) return "";
        return s.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    private String avTransport(String action, String body) {
        if ("SetAVTransportURI".equals(action) || "SetNextAVTransportURI".equals(action)) {
            String uri = unescape(tag(body, "CurrentURI"));
            String meta = unescape(tag(body, "CurrentURIMetaData"));
            if (uri == null) uri = "";
            uri = uri.trim();
            if (uri.length() == 0) {
                return avtResponse(action, "&lt;ERR 无效地址&gt;");
            }
            if ("SetNextAVTransportURI".equals(action)) {
                L.i("DLNA 收到下一集地址（暂存，播完当前后由播放器自行续播）: " + uri);
                return avtResponse(action, "OK");
            }
            return pushToPlayer(uri, meta);
        }
        if ("Play".equals(action) || "Pause".equals(action) || "Stop".equals(action)
                || "Next".equals(action) || "Previous".equals(action)) {
            String cmd = "Play".equals(action) ? "play"
                    : ("Pause".equals(action) ? "pause"
                    : ("Stop".equals(action) ? "stop"
                    : ("Next".equals(action) ? "next" : "prev")));
            transport = "Play".equals(action) ? "PLAYING"
                    : ("Pause".equals(action) ? "PAUSED_PLAYBACK" : "STOPPED");
            String r;
            try {
                // Stop 统一按暂停处理：外部播放器多为「无 stop 语义」，暂停比退出更符合遥控预期
                r = MediaControl.command(ctx, "stop".equals(cmd) ? "pause" : cmd);
            } catch (Throwable t) {
                r = "ERR " + t;
            }
            L.i("DLNA " + action + " → MediaSession: " + r);
            // 播放动作也点亮屏幕（部分控制端先 SetAVTransportURI 再 Play，也有直接 Play 的）
            if ("Play".equals(action)) wakeScreenIfOff("播放");
            return avtResponse(action, "OK");
        }
        if ("Seek".equals(action)) {
            long target = 0L;
            try { target = Long.parseLong(tag(body, "Target").trim()); } catch (Throwable ignored) {}
            seekBaseSec = target;
            seekBaseAt = System.currentTimeMillis();
            L.i("DLNA Seek 到 " + target + " 秒（进度以本地播放器为准，仅记录基准）");
            return avtResponse(action, "OK");
        }
        if ("GetTransportInfo".equals(action)) {
            return avtResponse(action, transport);
        }
        if ("GetPositionInfo".equals(action)) {
            long pos = positionSec();
            long dur = durationSec;
            return avtResponse(action, pos + "|" + dur + "|" + curUri);
        }
        if ("GetMediaInfo".equals(action)) {
            return avtResponse(action, durationSec + "|" + curUri);
        }
        if ("GetTransportSettings".equals(action)) return avtResponse(action, "NORMAL");
        if ("GetDeviceCapabilities".equals(action)) return avtResponse(action, "NONE|NONE");
        if ("GetCurrentTransportActions".equals(action)) return avtResponse(action, "Play,Pause,Stop,Seek");
        if ("SetPlayMode".equals(action)) return avtResponse(action, "OK");
        return avtResponse(action, "OK");
    }

    private long positionSec() {
        if (transport == null || !"PLAYING".equals(transport)) return seekBaseSec;
        long base = seekBaseSec;
        if (seekBaseAt > 0) base += (System.currentTimeMillis() - seekBaseAt) / 1000L;
        if (durationSec > 0 && base > durationSec) base = durationSec;
        return base;
    }

    /**
     * 屏幕灭时点亮：DLNA 收到推流（SetAVTransportURI）或播放（Play）时调用。
     *
     * <p>异步执行，不阻塞 SOAP 响应：亮屏内部走 root keyevent(≤3s) + 全屏通知兜底，
     * 同步跑会把控制端的 HTTP 请求拖到数秒。
     * 开关由 {@link Prefs#dlnaWakeOnPlay(Context)} 控制，默认开。
     */
    private void wakeScreenIfOff(final String why) {
        wakeScreenIfOff(why, false);
    }

    /**
     * 亮屏。sync=true 时在当前线程等亮屏完成再返回
     * （用于投屏推流：必须先亮屏再拉播放器，否则透明的
     * WakeActivity 会后到把播放器顶到后台 →「投屏后没前台播放」）。
     */
    private void wakeScreenIfOff(final String why, final boolean sync) {
        try {
            if (!Prefs.dlnaWakeOnPlay(ctx)) return;
        } catch (Throwable ignored) { return; }
        Runnable r = new Runnable() {
            @Override public void run() {
                try {
                    android.os.PowerManager pm = (android.os.PowerManager)
                            ctx.getSystemService(Context.POWER_SERVICE);
                    boolean interactive = false;
                    try {
                        if (pm != null) {
                            if (android.os.Build.VERSION.SDK_INT >= 20) interactive = pm.isInteractive();
                            else interactive = pm.isScreenOn();
                        }
                    } catch (Throwable ignored) {}
                    if (interactive) {
                        L.i("DLNA " + why + " 亮屏：屏幕已亮，无需唤醒");
                        return;
                    }
                    String r = new NoRootExecutor(ctx).wakeScreen();
                    L.i("DLNA " + why + " 亮屏结果: " + r);
                } catch (Throwable e) {
                    L.w("DLNA " + why + " 亮屏失败: " + e);
                }
            }
        };
        if (sync) {
            r.run();
            // 注意：亮屏会多等 1.5 秒 ——透明 WakeActivity 属于前台启动的
            // Activity，1.2 秒后才自己 finish；若在它退场前就去启动播放器，
            // 播放器就被它抽到后台。等它结束再继续；
            // 若屏幕本来就亮（未走亮屏），这里不会白等。
            try { Thread.sleep(1500); } catch (Throwable ignored) {}
            return;
        }
        Thread t = new Thread(r, "dlna-wake");
        t.setDaemon(true);
        t.start();
    }

    /** 核心：把收到的网络地址交给外部播放器（复用「播放器广播」Intent 配置）。 */
    private String pushToPlayer(String uri, String meta) {
        wakeScreenIfOff("投屏推流", true);   // 同步：先亮屏再拉播放器
        curUri = uri;
        curMeta = meta == null ? "" : meta;
        transport = "TRANSITIONING";
        playSeq++;
        seekBaseSec = 0L;
        seekBaseAt = System.currentTimeMillis();
        durationSec = parseDurationMs(meta);
        boolean ok = false;
        String how = playerLabel();
        try {
            ok = ExternalIme.play(ctx, uri);
        } catch (Throwable t) {
            lastErr = String.valueOf(t);
            L.e("DLNA 转交播放器失败: " + t);
        }
        transport = ok ? "PLAYING" : "STOPPED";
        if (!ok) lastErr = "播放器 Intent 未发出（检查 App 内播放器配置）";
        L.i("DLNA 投屏地址: " + uri);
        L.i("DLNA 已转交 " + how + (ok ? " 播放" : " 失败"));
        return avtResponse("SetAVTransportURI", ok ? "OK" : "ERR");
    }

    private static long parseDurationMs(String meta) {
        try {
            Matcher m = Pattern.compile("duration=\"?([0-9:.]+)\"?").matcher(meta == null ? "" : meta);
            if (m.find()) {
                String d = m.group(1);
                String[] p = d.split(":");
                if (p.length == 3) {
                    long hh = Long.parseLong(p[0]);
                    long mm = Long.parseLong(p[1]);
                    double ss = Double.parseDouble(p[2]);
                    return (long) (hh * 3600 + mm * 60 + ss);
                }
            }
        } catch (Throwable ignored) {}
        return 0L;
    }

    private String renderingControl(String action, String body) {
        if ("SetVolume".equals(action)) {
            int v = volume;
            try { v = Integer.parseInt(tag(body, "DesiredVolume").trim()); } catch (Throwable ignored) {}
            volume = Math.max(0, Math.min(100, v));
            applyVolume();
            return rcsResponse(action, "OK");
        }
        if ("GetVolume".equals(action)) return rcsResponse(action, String.valueOf(volume));
        if ("SetMute".equals(action)) {
            String d = tag(body, "DesiredMute").trim();
            muted = "1".equals(d) || "true".equalsIgnoreCase(d);
            applyVolume();
            return rcsResponse(action, "OK");
        }
        if ("GetMute".equals(action)) return rcsResponse(action, muted ? "1" : "0");
        if ("GetVolumeDBRange".equals(action)) return rcsResponse(action, "-6000|0");
        if ("ListPresets".equals(action)) return rcsResponse(action, "FactoryDefaults");
        if ("SelectPreset".equals(action)) return rcsResponse(action, "OK");
        return rcsResponse(action, "OK");
    }

    private void applyVolume() {
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            int v = muted ? 0 : Math.round(max * (volume / 100f));
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0);
            L.i("DLNA 音量设为 " + (muted ? "静音" : (volume + "%")));
        } catch (Throwable t) {
            L.w("DLNA 设置音量失败: " + t);
        }
    }

    private String connectionManager(String action) {
        if ("GetProtocolInfo".equals(action)) {
            String sink = "http-get:*:video/mp4:*,"
                    + "http-get:*:video/x-matroska:*,"
                    + "http-get:*:video/mpeg:*,"
                    + "http-get:*:video/quicktime:*,"
                    + "http-get:*:video/x-flv:*,"
                    + "http-get:*:video/webm:*,"
                    + "http-get:*:application/vnd.apple.mpegurl:*,"
                    + "http-get:*:application/x-mpegURL:*,"
                    + "http-get:*:audio/mpeg:*,"
                    + "http-get:*:audio/mp4:*,"
                    + "http-get:*:audio/x-flac:*,"
                    + "http-get:*:audio/wav:*";
            return cmsResponse(action, "|" + sink);
        }
        if ("GetCurrentConnectionIDs".equals(action)) return cmsResponse(action, "0");
        if ("GetCurrentConnectionInfo".equals(action)) {
            return cmsResponse(action, "0|0|0|0|*|http-get:*:*:*|OK");
        }
        return cmsResponse(action, "OK");
    }

    /* ---------------- SOAP 响应构造 ---------------- */

    private static final String SOAP_HEAD =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n"
                    + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                    + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                    + "<s:Body>";

    private static final String SOAP_TAIL = "</s:Body></s:Envelope>";

    private String avtResponse(String action, String v) {
        String in = "u";
        StringBuilder sb = new StringBuilder(SOAP_HEAD);
        sb.append('<').append(in).append(':').append(action).append("Response ")
                .append("xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">");
        if ("SetAVTransportURI".equals(action) || "SetNextAVTransportURI".equals(action)) {
            sb.append("<Result>").append(esc(v)).append("</Result>");
        } else if ("GetTransportInfo".equals(action)) {
            sb.append("<CurrentTransportState>").append(v).append("</CurrentTransportState>")
                    .append("<CurrentTransportStatus>OK</CurrentTransportStatus>")
                    .append("<CurrentSpeed>1</CurrentSpeed>");
        } else if ("GetPositionInfo".equals(action)) {
            String[] p = split3(v);
            sb.append("<Track>1</Track><TrackDuration>").append(hms(p[1])).append("</TrackDuration>")
                    .append("<TrackMetaData>").append(esc(curMeta)).append("</TrackMetaData>")
                    .append("<TrackURI>").append(esc(p[2])).append("</TrackURI>")
                    .append("<RelTime>").append(hms(p[0])).append("</RelTime>")
                    .append("<AbsTime>").append(hms(p[0])).append("</AbsTime>")
                    .append("<RelCount>0</RelCount><AbsCount>0</AbsCount>");
        } else if ("GetMediaInfo".equals(action)) {
            String[] p = split2(v);
            sb.append("<NrTracks>1</NrTracks><MediaDuration>").append(hms(p[0])).append("</MediaDuration>")
                    .append("<CurrentURI>").append(esc(p[1])).append("</CurrentURI>")
                    .append("<CurrentURIMetaData>").append(esc(curMeta)).append("</CurrentURIMetaData>")
                    .append("<NextURI></NextURI><NextURIMetaData></NextURIMetaData>")
                    .append("<PlayMedium>NETWORK</PlayMedium><RecordMedium>NOT_IMPLEMENTED</RecordMedium>")
                    .append("<WriteStatus>NOT_IMPLEMENTED</WriteStatus>");
        } else if ("GetTransportSettings".equals(action)) {
            sb.append("<PlayMode>NORMAL</PlayMode><RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>");
        } else if ("GetDeviceCapabilities".equals(action)) {
            String[] p = split2(v);
            sb.append("<PlayMedia>").append(p[0]).append("</PlayMedia>")
                    .append("<RecMedia>").append(p[1]).append("</RecMedia>")
                    .append("<RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>");
        } else if ("GetCurrentTransportActions".equals(action)) {
            sb.append("<Actions>").append(v).append("</Actions>");
        }
        sb.append("</").append(in).append(':').append(action).append("Response>");
        sb.append(SOAP_TAIL);
        return xmlResponse(sb.toString());
    }

    private String rcsResponse(String action, String v) {
        String in = "u";
        StringBuilder sb = new StringBuilder(SOAP_HEAD);
        sb.append('<').append(in).append(':').append(action).append("Response ")
                .append("xmlns:u=\"urn:schemas-upnp-org:service:RenderingControl:1\">");
        if ("GetVolume".equals(action)) {
            sb.append("<CurrentVolume>").append(v).append("</CurrentVolume>");
        } else if ("GetMute".equals(action)) {
            sb.append("<CurrentMute>").append(v).append("</CurrentMute>");
        } else if ("GetVolumeDBRange".equals(action)) {
            String[] p = split2(v);
            sb.append("<MinValue>").append(p[0]).append("</MinValue>")
                    .append("<MaxValue>").append(p[1]).append("</MaxValue>");
        } else if ("ListPresets".equals(action)) {
            sb.append("<CurrentPresetNameList>").append(v).append("</CurrentPresetNameList>");
        }
        sb.append("</").append(in).append(':').append(action).append("Response>");
        sb.append(SOAP_TAIL);
        return xmlResponse(sb.toString());
    }

    private String cmsResponse(String action, String v) {
        String in = "u";
        StringBuilder sb = new StringBuilder(SOAP_HEAD);
        sb.append('<').append(in).append(':').append(action).append("Response ")
                .append("xmlns:u=\"urn:schemas-upnp-org:service:ConnectionManager:1\">");
        if ("GetProtocolInfo".equals(action)) {
            String[] p = split2(v);
            sb.append("<Source>").append(esc(p[0])).append("</Source>")
                    .append("<Sink>").append(esc(p[1])).append("</Sink>");
        } else if ("GetCurrentConnectionIDs".equals(action)) {
            sb.append("<ConnectionIDs>").append(v).append("</ConnectionIDs>");
        } else if ("GetCurrentConnectionInfo".equals(action)) {
            String[] p = split7(v);
            sb.append("<RcsID>").append(p[0]).append("</RcsID>")
                    .append("<AvTransportID>").append(p[1]).append("</AvTransportID>")
                    .append("<ProtocolInfo>").append(esc(p[5])).append("</ProtocolInfo>")
                    .append("<PeerConnectionManager>").append(esc(p[4])).append("</PeerConnectionManager>")
                    .append("<PeerConnectionID>").append(p[3]).append("</PeerConnectionID>")
                    .append("<Direction>Input</Direction>")
                    .append("<Status>").append(p[6]).append("</Status>");
        }
        sb.append("</").append(in).append(':').append(action).append("Response>");
        sb.append(SOAP_TAIL);
        return xmlResponse(sb.toString());
    }

    private String soapFault(int code, String desc) {
        String xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<s:Body><s:Fault><faultcode>s:Client</faultcode>"
                + "<faultstring>UPnPError</faultstring><detail>"
                + "<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">"
                + "<errorCode>" + code + "</errorCode>"
                + "<errorDescription>" + desc + "</errorDescription>"
                + "</UPnPError></detail></s:Fault></s:Body></s:Envelope>";
        String reason = code == 401 ? "Unauthorized" : (code == 404 ? "Not Found" : "Internal Server Error");
        return "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: text/xml; charset=\"utf-8\"\r\n"
                + "Content-Length: " + xml.getBytes().length + "\r\n"
                + "Connection: close\r\n\r\n" + xml;
    }

    private static String[] split2(String v) {
        String[] p = (v == null ? "" : v).split("\\|", -1);
        String a = p.length > 0 ? p[0] : "";
        String b = p.length > 1 ? p[1] : "";
        return new String[]{a, b};
    }

    private static String[] split3(String v) {
        String[] p = (v == null ? "" : v).split("\\|", -1);
        String a = p.length > 0 ? p[0] : "";
        String b = p.length > 1 ? p[1] : "";
        String c = p.length > 2 ? p[2] : "";
        return new String[]{a, b, c};
    }

    private static String[] split7(String v) {
        String[] p = (v == null ? "" : v).split("\\|", -1);
        String[] r = new String[7];
        for (int i = 0; i < 7; i++) r[i] = i < p.length ? p[i] : "";
        return r;
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private static String hms(String sec) {
        long s = 0;
        try { s = (long) Double.parseDouble(sec.trim()); } catch (Throwable ignored) {}
        if (s < 0) s = 0;
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    /* =================================================================
     * GENA 事件订阅（订阅成功即可，不主动推送）
     * ================================================================= */

    private String handleEvent(String method, String path, Map<String, String> headers) {
        if ("SUBSCRIBE".equals(method)) {
            String sid = headers.get("sid");
            String cb = headers.get("callback");
            int timeout = 1800;
            String t = headers.get("timeout");
            if (t != null) {
                String n = t.replace("Second-", "").trim();
                try { timeout = Integer.parseInt(n); } catch (Throwable ignored) {}
            }
            if (sid == null || sid.trim().length() == 0) {
                sid = "uuid:" + UUID.randomUUID().toString();
                subs.add(new String[]{sid, cb == null ? "" : cb, "0"});
            }
            L.i("DLNA 事件订阅: " + sid);
            return "HTTP/1.1 200 OK\r\n"
                    + "SID: " + sid + "\r\n"
                    + "TIMEOUT: Second-" + timeout + "\r\n"
                    + "SERVER: Android/ht-server UPnP/1.0 DMR/1.0\r\n"
                    + "Content-Length: 0\r\n"
                    + "Connection: close\r\n\r\n";
        }
        if ("UNSUBSCRIBE".equals(method)) {
            String sid = headers.get("sid");
            if (sid != null) {
                synchronized (subs) {
                    for (int i = subs.size() - 1; i >= 0; i--) {
                        if (sid.equals(subs.get(i)[0])) subs.remove(i);
                    }
                }
            }
            L.i("DLNA 取消事件订阅: " + sid);
            return "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
        }
        return "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
    }

    /* =================================================================
     * 设备描述 / SCPD
     * ================================================================= */

    private String deviceDescription(String host) {
        String base = "http://" + (localIp == null ? "127.0.0.1" : localIp) + ":" + port;
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n")
                .append("<root xmlns=\"urn:schemas-upnp-org:device-1-0\">")
                .append("<specVersion><major>1</major><minor>0</minor></specVersion>")
                .append("<device>")
                .append("<deviceType>").append(DEVICE_TYPE).append("</deviceType>")
                .append("<friendlyName>").append(esc(friendly)).append("</friendlyName>")
                .append("<manufacturer>ht-server</manufacturer>")
                .append("<modelDescription>DLNA 投屏接收（转交本机播放器）</modelDescription>")
                .append("<modelName>").append(esc(model)).append("</modelName>")
                .append("<modelNumber>1.0</modelNumber>")
                .append("<serialNumber>1</serialNumber>")
                .append("<UDN>").append(uuid).append("</UDN>")
                .append("<dlna:X_DLNADOC xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">DMR-1.50</dlna:X_DLNADOC>")
                .append("<serviceList>")
                .append(serviceEntry(AVT_TYPE, "urn:upnp-org:serviceId:AVTransport", "/AVTransport.xml",
                        "/control/AVTransport", "/event/AVTransport"))
                .append(serviceEntry(RCS_TYPE, "urn:upnp-org:serviceId:RenderingControl", "/RenderingControl.xml",
                        "/control/RenderingControl", "/event/RenderingControl"))
                .append(serviceEntry(CMS_TYPE, "urn:upnp-org:serviceId:ConnectionManager", "/ConnectionManager.xml",
                        "/control/ConnectionManager", "/event/ConnectionManager"))
                .append("</serviceList>")
                .append("<presentationURL>").append(base).append("/</presentationURL>")
                .append("</device></root>");
        return sb.toString();
    }

    private String serviceEntry(String type, String id, String scpd, String control, String event) {
        return "<service><serviceType>" + type + "</serviceType>"
                + "<serviceId>" + id + "</serviceId>"
                + "<SCPDURL>" + abs(scpd) + "</SCPDURL>"
                + "<controlURL>" + abs(control) + "</controlURL>"
                + "<eventSubURL>" + abs(event) + "</eventSubURL></service>";
    }

    /** 统一把路径改成绝对 URL：部分控制端只接受绝对地址，相对路径直接判无效。 */
    private String abs(String path) {
        String ip = localIp;
        if (ip == null) ip = "127.0.0.1";
        return "http://" + ip + ":" + port + path;
    }

    private String scpd(String type, String actions) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n"
                + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion>"
                + actions
                + "<serviceStateTable>"
                + stateVar("A_ARG_TYPE_InstanceID", "ui4", false)
                + stateVar("AVTransportURI", "string", false)
                + stateVar("AVTransportURIMetaData", "string", false)
                + stateVar("CurrentTransportState", "string", false)
                + stateVar("CurrentTransportStatus", "string", false)
                + stateVar("CurrentSpeed", "string", false)
                + stateVar("TransportPlaySpeed", "string", false)
                + stateVar("TransportStatus", "string", false)
                + stateVar("PlaybackStorageMedium", "string", false)
                + stateVar("NumberOfTracks", "ui4", false)
                + stateVar("CurrentTrack", "ui4", false)
                + stateVar("CurrentTrackDuration", "string", false)
                + stateVar("CurrentTrackMetaData", "string", false)
                + stateVar("CurrentTrackURI", "string", false)
                + stateVar("RelativeTimePosition", "string", false)
                + stateVar("AbsoluteTimePosition", "string", false)
                + stateVar("RelativeCounterPosition", "i4", false)
                + stateVar("AbsoluteCounterPosition", "i4", false)
                + stateVar("NextAVTransportURI", "string", false)
                + stateVar("NextAVTransportURIMetaData", "string", false)
                + stateVar("PlayMode", "string", false)
                + stateVar("A_ARG_TYPE_SeekMode", "string", false)
                + stateVar("A_ARG_TYPE_SeekTarget", "string", false)
                + stateVar("A_ARG_TYPE_SeekMode2", "string", false)
                + stateVar("TransportState", "string", false)
                + stateVar("Volume", "ui2", false)
                + stateVar("Mute", "boolean", false)
                + stateVar("PresetNameList", "string", false)
                + stateVar("VolumeDB", "i2", false)
                + "</serviceStateTable></scpd>";
    }

    private static String stateVar(String name, String type, boolean evented) {
        return "<stateVariable sendEvents=\"" + (evented ? "yes" : "no") + "\">"
                + "<name>" + name + "</name><dataType>" + type + "</dataType></stateVariable>";
    }

    private static String act(String name, String... args) {
        StringBuilder sb = new StringBuilder("<action><name>" + name + "</name>");
        if (args != null && args.length > 0) {
            sb.append("<argumentList>");
            for (String a : args) sb.append(a);
            sb.append("</argumentList>");
        }
        sb.append("</action>");
        return sb.toString();
    }

    /** 入参：<argument><name>..</name><direction>in</direction><relatedStateVariable>..</relatedStateVariable> */
    private static String in(String name, String var) {
        return "<argument><name>" + name + "</name><direction>in</direction>"
                + "<relatedStateVariable>" + var + "</relatedStateVariable></argument>";
    }

    private static String out(String name, String var) {
        return "<argument><name>" + name + "</name><direction>out</direction>"
                + "<relatedStateVariable>" + var + "</relatedStateVariable></argument>";
    }

    private static final String AVT_ACTIONS =
            "<actionList>"
                    + act("SetAVTransportURI",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("CurrentURI", "AVTransportURI"),
                    in("CurrentURIMetaData", "AVTransportURIMetaData"))
                    + act("SetNextAVTransportURI",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("NextURI", "NextAVTransportURI"),
                    in("NextURIMetaData", "NextAVTransportURIMetaData"))
                    + act("Play",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("Speed", "TransportPlaySpeed"))
                    + act("Pause",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"))
                    + act("Stop",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"))
                    + act("Seek",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("Unit", "A_ARG_TYPE_SeekMode"),
                    in("Target", "A_ARG_TYPE_SeekTarget"))
                    + act("Next",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"))
                    + act("Previous",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"))
                    + act("GetTransportInfo",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    out("CurrentTransportState", "CurrentTransportState"),
                    out("CurrentTransportStatus", "CurrentTransportStatus"),
                    out("CurrentSpeed", "TransportPlaySpeed"))
                    + act("GetPositionInfo",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    out("Track", "CurrentTrack"),
                    out("TrackDuration", "CurrentTrackDuration"),
                    out("TrackMetaData", "CurrentTrackMetaData"),
                    out("TrackURI", "CurrentTrackURI"),
                    out("RelTime", "RelativeTimePosition"),
                    out("AbsTime", "AbsoluteTimePosition"),
                    out("RelCount", "RelativeCounterPosition"),
                    out("AbsCount", "AbsoluteCounterPosition"))
                    + act("GetMediaInfo",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    out("NrTracks", "NumberOfTracks"),
                    out("MediaDuration", "CurrentTrackDuration"),
                    out("CurrentURI", "AVTransportURI"),
                    out("CurrentURIMetaData", "AVTransportURIMetaData"),
                    out("NextURI", "NextAVTransportURI"),
                    out("NextURIMetaData", "NextAVTransportURIMetaData"),
                    out("PlayMedium", "PlaybackStorageMedium"),
                    out("RecordMedium", "PlaybackStorageMedium"),
                    out("WriteStatus", "TransportStatus"))
                    + act("GetTransportSettings",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    out("PlayMode", "PlayMode"),
                    out("RecQualityMode", "PlayMode"))
                    + act("GetDeviceCapabilities",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    out("PlayMedia", "TransportPlaySpeed"),
                    out("RecMedia", "TransportPlaySpeed"),
                    out("RecQualityModes", "TransportPlaySpeed"))
                    + act("GetCurrentTransportActions",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    out("Actions", "A_ARG_TYPE_SeekMode"))
                    + act("SetPlayMode",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("NewPlayMode", "PlayMode"))
                    + "</actionList>";

    private static final String RCS_ACTIONS =
            "<actionList>"
                    + act("SetVolume",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("Channel", "A_ARG_TYPE_SeekMode"),
                    in("DesiredVolume", "Volume"))
                    + act("GetVolume",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("Channel", "A_ARG_TYPE_SeekMode"),
                    out("CurrentVolume", "Volume"))
                    + act("SetMute",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("Channel", "A_ARG_TYPE_SeekMode"),
                    in("DesiredMute", "Mute"))
                    + act("GetMute",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("Channel", "A_ARG_TYPE_SeekMode"),
                    out("CurrentMute", "Mute"))
                    + act("GetVolumeDBRange",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("Channel", "A_ARG_TYPE_SeekMode"),
                    out("MinValue", "VolumeDB"),
                    out("MaxValue", "VolumeDB"))
                    + act("ListPresets",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    out("CurrentPresetNameList", "PresetNameList"))
                    + act("SelectPreset",
                    in("InstanceID", "A_ARG_TYPE_InstanceID"),
                    in("PresetName", "PresetNameList"))
                    + "</actionList>";

    private static final String CMS_ACTIONS =
            "<actionList>"
                    + act("GetProtocolInfo",
                    out("Source", "A_ARG_TYPE_SeekMode"),
                    out("Sink", "A_ARG_TYPE_SeekMode"))
                    + act("GetCurrentConnectionIDs",
                    out("ConnectionIDs", "A_ARG_TYPE_SeekMode"))
                    + act("GetCurrentConnectionInfo",
                    in("ConnectionID", "A_ARG_TYPE_InstanceID"),
                    out("RcsID", "A_ARG_TYPE_InstanceID"),
                    out("AvTransportID", "A_ARG_TYPE_InstanceID"),
                    out("ProtocolInfo", "A_ARG_TYPE_SeekMode"),
                    out("PeerConnectionManager", "A_ARG_TYPE_SeekMode"),
                    out("PeerConnectionID", "A_ARG_TYPE_InstanceID"),
                    out("Direction", "A_ARG_TYPE_SeekMode"),
                    out("Status", "A_ARG_TYPE_SeekMode"))
                    + "</actionList>";
}