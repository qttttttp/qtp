package com.htserver;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

/**
 * \u5c40\u57df\u7f51 IP \u68c0\u6d4b\u3002
 *
 * <p>ht-server \u8981\u5728\u300c\u6709\u5c40\u57df\u7f51 IP\u300d\u65f6\u624d\u62c9\u8d77\u7aef\u53e3\u670d\u52a1\uff0c\u5426\u5219\u65e0\u8bba WiFi
 * \u5c1a\u672a\u8fde\u4e0a\u3001\u8fd8\u662f\u5c1a\u672a\u5f00\u70ed\u70b9\uff0c\u90fd\u4e0d\u5e94\u8be5\u8d77\u670d\u52a1（\u7aef\u53e3\u542c\u8d77\u6765\u4e5f\n * \u63a5\u4e0d\u5230\u4efb\u4f55\u4e1c\u897f\uff0c\u767d\u8017\u7535\uff09\u3002\u8fd9\u91cc\u7684\u5224\u5b9a\u5305\u542b\u666e\u901a WiFi\u3001\u81ea\u5efa\u70ed\u70b9\uff08ap0/swlan0/softap）、
 * \u4ee5\u53ca\u7f51\u7ebf（eth0\uff09\u7b49\u4efb\u4f55\u6709\u975e\u56de\u73af IPv4 \u7684\u60c5\u51b5\u3002
 */
public final class LanNet {
    private LanNet() {}

    /**
     * \u5f53\u524d\u662f\u5426\u6709\u53ef\u7528\u7684\u5c40\u57df\u7f51 IPv4 \u5730\u5740\uff08\u542b\u666e\u901a WiFi\u3001\u81ea\u5efa\u70ed\u70b9\u3001\u7f51\u7ebf\uff09\u3002
     * \u56de\u8fd4\u90a3\u4e2a IP\uff0c\u6ca1\u6709\u5219\u8fd4\u56de null\u3002
     */
    public static String localIpv4() {
        try {
            Enumeration<NetworkInterface> nifs = NetworkInterface.getNetworkInterfaces();
            if (nifs == null) return null;
            String fallback = null;
            while (nifs.hasMoreElements()) {
                NetworkInterface nif = nifs.nextElement();
                if (nif == null) continue;
                try {
                    if (!nif.isUp() || nif.isLoopback()) continue;
                } catch (Throwable ignored) { continue; }
                String nm = nif.getName() == null ? "" : nif.getName().toLowerCase(java.util.Locale.US);
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address)) continue;
                    if (a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip == null || ip.length() == 0) continue;
                    // \u4f18\u5148 wlan/eth/热点网卡（ap\u5f00\u5934\u7684\u70ed\u70b9\u63a5\u53e3\uff1bandroid \u5e38\u89c1 ap0/swlan0/softap0\uff09
                    if (nm.startsWith("wlan") || nm.startsWith("eth")
                            || nm.startsWith("ap") || nm.startsWith("swlan")
                            || nm.startsWith("softap") || nm.startsWith("rndis")) {
                        return ip;
                    }
                    if (fallback == null) fallback = ip;
                }
            }
            return fallback;
        } catch (Throwable t) {
            L.w("\u679a\u4e3e\u7f51\u5361\u5931\u8d25: " + t);
            return null;
        }
    }

    /** \u5f53\u524d\u662f\u5426\u6709\u5c40\u57df\u7f51 IP\u3002 */
    public static boolean hasIp() {
        return localIpv4() != null;
    }
}
