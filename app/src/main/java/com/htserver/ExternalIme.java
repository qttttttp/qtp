package com.htserver;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/**
 * 可配置 Intent 广播通道（Tasker 式，无需 root）。
 *
 * 两条分类通道共用本解析器：
 *  1) 输入法广播（Prefs.extIntentCfg）：默认同文 Trime 的 com.osfans.trime.Commit_tasker；
 *  2) 播放器广播（Prefs.playerIntentCfg）：默认 MX Player（ACTION_VIEW + 视频 Uri）。
 *
 * 配置串序列化格式（每行一条，"|" 分隔，值可含 %TEXT% 占位符）：
 *   A|<action>                （action，必填）
 *   M|activity                （发送方式：activity=startActivity；缺省/broadcast=sendBroadcast）
 *   PKG|<package>             （可选，指定接收包名）
 *   CAT|<category>            （可多行，多个分类）
 *   FLAG|<intFlags>           （可选，十进制 Intent flags）
 *   DATA|<uri>                （可选，setData；%TEXT% 会替换为本次文本/链接）
 *   TYPE|<mimeType>           （可选，setType，如 video/*）
 *   E|<类型>|<key>|<值>        （可多行；类型 s/i/l/b/f；%TEXT% 会替换）
 * 值里的 %TEXT% 会在发送时替换为实际文字或视频链接。
 * 通道：0=仅内置输入法 1=第三方广播 2=两者都发（仅对输入法有意义）。
 */
public final class ExternalIme {
    public static final String DEFAULT_ACTION = "com.ok.text";
    public static final String DEFAULT_EXTRA = "text";
    public static final String DEFAULT_PREFIX = "a";

    /** 输入法默认完整配置串：Trime 协议，text = "a"+文字。 */
    public static final String DEFAULT_CFG =
            "A|" + DEFAULT_ACTION + "\nE|s|" + DEFAULT_EXTRA + "|" + DEFAULT_PREFIX + "%TEXT%";

    /** 播放器默认配置：MX Player 免费版，ACTION_VIEW + 视频 Uri。 */
    public static final String DEFAULT_PLAYER_CFG =
            "# MX Player（免费版）播放视频链接\n"
            + "M|activity\n"
            + "A|android.intent.action.VIEW\n"
            + "PKG|com.mxtech.videoplayer.ad\n"
            + "DATA|%TEXT%\n"
            + "TYPE|video/*\n"
            + "FLAG|268435456";   // FLAG_ACTIVITY_NEW_TASK

    /** 预设按钮模板：偶数下标=按钮名，奇数下标=配置串（成对）。 */
    public static final String[] PRESETS = {
            "中文兔",   "A|com.ok.text\nE|s|text|a%TEXT%",
            // v87b: 与 Tasker 实测成功的写法对齐 —— 必须显式写 PKG|com.ok，
            // Android 8+ 隐式广播会被系统限制（尤其 API 30+ 包可见性过滤），不带包名对方收不到
            // v122: 与中文兔/默认协议一致，text 值前加 'a' 前缀（a%TEXT%）
            "ok影视",   "A|com.ok.text\nPKG|com.ok\nE|s|text|a%TEXT%",
            "ADB输入法",    "A|ADB_INPUT_TEXT\nE|s|msg|%TEXT%",
            "MX Player",   DEFAULT_PLAYER_CFG,
            "MX Player Pro",
                           "# MX Player Pro（付费版）播放视频链接\n"
                         + "M|activity\n"
                         + "A|android.intent.action.VIEW\n"
                         + "PKG|com.mxtech.videoplayer.pro\n"
                         + "DATA|%TEXT%\n"
                         + "TYPE|video/*\n"
                         + "FLAG|268435456",
    };

    /** 按分类返回预设按钮：[0]=输入法按钮名数组 [1]=输入法配置 依次。 */
    public static String[] presetNames(boolean player) {
        if (player) return new String[]{"MX Player", "MX Player Pro"};
        return new String[]{"中文兔", "ok影视", "ADB输入法"};
    }
    public static String presetCfg(String name) {
        for (int i = 0; i < PRESETS.length; i += 2) {
            if (PRESETS[i].equals(name)) return PRESETS[i + 1];
        }
        return "";
    }

    private ExternalIme() {}

    private static class Extra {
        char type;      // s/i/l/b/f
        String key;
        String val;
        Extra(char t, String k, String v) { type = t; key = k; val = v; }
    }

    private static class Config {
        String action = "";
        String pkg = "";
        List<String> cats = new ArrayList<String>();
        int flags = 0;
        String data = "";
        String type = "";
        String mode = "broadcast";   // activity / broadcast
        List<Extra> extras = new ArrayList<Extra>();
        boolean hasAction = false;
    }

    /** 解析配置串；容错：非法行跳过。 */
    static Config parseConfig(String cfg) {
        Config c = new Config();
        if (cfg == null || cfg.trim().length() == 0) return c;
        String[] lines = cfg.split("\n");
        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            if (line.length() == 0 || line.startsWith("#")) continue;
            String[] p = line.split("\\|", 4);
            if (p.length < 2) continue;
            String k = p[0];
            if ("A".equals(k)) { c.action = p[1].trim(); c.hasAction = c.action.length() > 0; }
            else if ("M".equals(k)) c.mode = p[1].trim();
            else if ("PKG".equals(k)) c.pkg = p[1].trim();
            else if ("CAT".equals(k)) { if (p[1].trim().length() > 0) c.cats.add(p[1].trim()); }
            else if ("FLAG".equals(k)) {
                try { c.flags = Integer.decode(p[1].trim()); } catch (Throwable ignored) {}
            }
            else if ("DATA".equals(k)) c.data = p[1].trim();
            else if ("TYPE".equals(k)) c.type = p[1].trim();
            else if ("E".equals(k) && p.length >= 4) {
                char t = p[1].trim().length() > 0 ? p[1].trim().charAt(0) : 's';
                String key = p[2].trim();
                String val = p[3]; // 值保留原样（含前导/尾随空格、%TEXT%）
                if (key.length() > 0) c.extras.add(new Extra(t, key, val));
            }
        }
        return c;
    }

    /** %TEXT% 替换：空文本时也替换成空串。 */
    private static String rep(String s, String text) {
        if (s == null) return "";
        return s.replace("%TEXT%", text == null ? "" : text);
    }

    /** 由配置串构建一个 Intent（所有支持 %TEXT% 的字段都替换）。 */
    private static Intent buildIntent(Config c, String text) {
        String action = c.hasAction ? rep(c.action, text) : DEFAULT_ACTION;
        Intent i = new Intent(action);
        String pkg = rep(c.pkg, text);
        if (pkg.length() > 0) i.setPackage(pkg);
        for (String cat : c.cats) i.addCategory(rep(cat, text));
        if (c.flags != 0) i.addFlags(c.flags);
        String data = rep(c.data, text);
        String type = rep(c.type, text);
        if (data.length() > 0 && type.length() > 0) {
            try { i.setDataAndType(Uri.parse(data), type); } catch (Throwable ignored) {}
        } else if (data.length() > 0) {
            try { i.setData(Uri.parse(data)); } catch (Throwable ignored) {}
        } else if (type.length() > 0) {
            i.setType(type);
        }
        for (Extra e : c.extras) {
            String val = rep(e.val, text);
            try {
                switch (e.type) {
                    case 'i': i.putExtra(e.key, Integer.parseInt(val.trim())); break;
                    case 'l': i.putExtra(e.key, Long.parseLong(val.trim())); break;
                    case 'b': i.putExtra(e.key, Boolean.parseBoolean(val.trim())); break;
                    case 'f': i.putExtra(e.key, Float.parseFloat(val.trim())); break;
                    case 's':
                    default:  i.putExtra(e.key, val); break;
                }
            } catch (Throwable t) {
                i.putExtra(e.key, val);
                L.w("extra " + e.key + " 按 " + e.type + " 解析失败，改用字符串: " + t);
            }
        }
        return i;
    }

    /** 通用发送：按配置里的 M| 决定 startActivity（activity）还是 sendBroadcast（默认）。 */
    public static boolean send(Context ctx, String cfg, String text) {
        if (cfg == null || cfg.trim().length() == 0) return false;
        try {
            Config c = parseConfig(cfg);
            Intent i = buildIntent(c, text);
            if ("activity".equalsIgnoreCase(c.mode)) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                L.i("播放器 Activity 已启动(" + rep(c.pkg, text) + "): " + rep(c.data, text));
            } else {
                // v87: 广播兜底投递 —— 带 FLAG_INCLUDE_STOPPED_PACKAGES（接收方在停止态也能收到）；
                // 若配置里没写 PKG，按 action 解析出所有能接收的包，逐个显式 setPackage 投递，
                // 避免 Android 8+ 隐式广播限制让接收方（ok影视这类）收不到。
                i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                String pkg = i.getPackage();
                int sentCnt = 1;
                if (pkg == null || pkg.length() == 0) {
                    try {
                        java.util.List<android.content.pm.ResolveInfo> ris =
                                ctx.getPackageManager().queryBroadcastReceivers(i, 0);
                        java.util.Set<String> done = new java.util.HashSet<String>();
                        done.add(ctx.getPackageName());
                        for (int k = 0; k < ris.size(); k++) {
                            String p2 = ris.get(k).activityInfo == null ? null
                                    : ris.get(k).activityInfo.packageName;
                            if (p2 == null || p2.length() == 0 || done.contains(p2)) continue;
                            done.add(p2);
                            Intent i2 = new Intent(i);
                            i2.setPackage(p2);
                            ctx.sendBroadcast(i2);
                            sentCnt++;
                        }
                    } catch (Throwable ignored) {}
                }
                if (sentCnt == 1) ctx.sendBroadcast(i);
                L.i("广播已发出: " + i.getAction()
                        + " pkg=" + (pkg == null ? "(未指定)" : pkg)
                        + " 投递包数=" + sentCnt
                        + " extras=" + i.getExtras());
            }
            return true;
        } catch (Throwable t) {
            L.e("Intent 发送失败: " + t);
            return false;
        }
    }

    /** 输入法上屏广播（兼容旧调用）：优先完整配置串，回退旧三项。 */
    public static boolean commit(Context ctx, String text) {
        // v92: 空字符串也要发广播 —— 接收方靠 text="" 清掉最后一个字
        if (text == null) text = "";
        String cfg = Prefs.extIntentCfg(ctx);
        if (cfg != null && cfg.trim().length() > 0) {
            boolean ok = send(ctx, cfg, text);
            if (ok) L.i("第三方输入法广播(完整配置): " + text);
            return ok;
        }
        // 回退旧配置：action + 单 extra + 前缀
        try {
            String action = Prefs.extImeAction(ctx);
            String extra = Prefs.extImeExtra(ctx);
            String prefix = Prefs.extImePrefix(ctx);
            String value = (prefix == null ? "" : prefix) + text;
            Intent i = new Intent(action);
            i.putExtra(extra, value);
            ctx.sendBroadcast(i);
            L.i("第三方输入法广播(旧配置): " + action + " " + extra + "=" + value);
            return true;
        } catch (Throwable t) {
            L.e("第三方输入法广播失败: " + t);
            return false;
        }
    }

    /**
     * v95: 追加式广播 —— 与 commit 相同，但自动给 Intent 加一个 extra 表示「不整段替换」：
     *   append=true（boolean）。接收方收到后应按追加/插入处理，而不是 setText 覆盖全文。
     */
    public static boolean commitAppend(Context ctx, String text) {
        if (text == null) text = "";
        String cfg = Prefs.extIntentCfg(ctx);
        if (cfg == null || cfg.trim().length() == 0) return commit(ctx, text);
        try {
            Config c = parseConfig(cfg);
            Intent i = buildIntent(c, text);
            i.putExtra("append", true);
            i.putExtra("ht_append", true);
            if ("activity".equalsIgnoreCase(c.mode)) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } else {
                i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                String pkg = i.getPackage();
                int sentCnt = 1;
                if (pkg == null || pkg.length() == 0) {
                    try {
                        java.util.List<android.content.pm.ResolveInfo> ris =
                                ctx.getPackageManager().queryBroadcastReceivers(i, 0);
                        java.util.Set<String> done = new java.util.HashSet<String>();
                        done.add(ctx.getPackageName());
                        for (int k = 0; k < ris.size(); k++) {
                            String p2 = ris.get(k).activityInfo == null ? null
                                    : ris.get(k).activityInfo.packageName;
                            if (p2 == null || p2.length() == 0 || done.contains(p2)) continue;
                            done.add(p2);
                            Intent i2 = new Intent(i);
                            i2.setPackage(p2);
                            ctx.sendBroadcast(i2);
                            sentCnt++;
                        }
                    } catch (Throwable ignored) {}
                }
                if (sentCnt == 1) ctx.sendBroadcast(i);
                L.i("广播已发出(追加): " + i.getAction()
                        + " pkg=" + (pkg == null ? "(未指定)" : pkg)
                        + " 投递包数=" + sentCnt
                        + " extras=" + i.getExtras());
            }
            return true;
        } catch (Throwable t) {
            L.e("Intent 追加发送失败: " + t);
            return false;
        }
    }

    /** 播放器广播：用配置好的 Intent 打开视频链接。 */
    public static boolean play(Context ctx, String url) {
        String cfg = Prefs.playerIntentCfg(ctx);
        if (cfg == null || cfg.trim().length() == 0) cfg = DEFAULT_PLAYER_CFG;
        return send(ctx, cfg, url);
    }

    /**
     * 判断文本是否为「网络视频链接」。
     *
     * 视频特征经常不在 URL 结尾，可能在路径中间、查询参数里、甚至被 URLEncode 过，
     * 所以这里分四类规则并行检查（详见 {@link #matchVideo}）：
     *   1) 视频扩展名：整条 URL 任意位置出现，且后跟 ? # / & 空格 或到结尾；
     *   2) 查询参数里的格式线索：format=mp4 / type=video / video/mp4 等；
     *   3) 视频站点域名：youtube / bilibili / 腾讯 / 芒果 / 抖音 等；
     *   4) 视频路径特征：/video/ /vod/ /m3u8 /hls/ /live/ 等。
     * 另外会把 URL 解码后再判断一遍，覆盖「跳转链接把真实视频地址编码在参数里」的情况。
     */
    public static boolean isWebVideo(String s) {
        if (s == null) return false;
        String t = s.trim().toLowerCase();
        if (!(t.startsWith("http://") || t.startsWith("https://"))) return false;
        if (matchVideo(t)) return true;
        try {
            String d = java.net.URLDecoder.decode(t, "UTF-8").toLowerCase();
            if (!d.equals(t) && matchVideo(d)) return true;
        } catch (Exception ignored) {
        }
        return false;
    }

    /** 视频特征匹配主体，t 必须为已转小写的完整 URL。 */
    private static boolean matchVideo(String t) {
        // 拆出 host 与 path（含 query），分别用于站点匹配和路径匹配
        String rest = t.replaceFirst("^https?://", "");
        int slash = rest.indexOf('/');
        String host = slash >= 0 ? rest.substring(0, slash) : rest;
        String tail = slash >= 0 ? rest.substring(slash) : "";
        int colon = host.indexOf(':');
        if (colon >= 0) host = host.substring(0, colon);

        // 1) 扩展名出现在任意位置（后跟边界即算，不再要求结尾）
        String[] exts = {".mp4", ".mkv", ".avi", ".mov", ".flv", ".webm", ".m3u8", ".ts",
                ".rmvb", ".rm", ".wmv", ".mpg", ".mpeg", ".m4v", ".m4s", ".3gp", ".vob",
                ".m2ts", ".ogv", ".mp3", ".m4a", ".mpd", ".f4v", ".asf", ".divx"};
        for (String e : exts) {
            int idx = t.indexOf(e);
            while (idx >= 0) {
                int p = idx + e.length();
                char after = p < t.length() ? t.charAt(p) : 0;
                if (after == 0 || after == '?' || after == '#' || after == '/'
                        || after == '&' || after == ' ' || after == '"' || after == '\'') return true;
                idx = t.indexOf(e, idx + 1);
            }
        }

        // 2) 查询参数里的格式线索（特征不在结尾的典型场景）
        String[] qHints = {"format=mp4", "format=m3u8", "format=flv", "fmt=mp4", "fmt=m3u8",
                "type=video", "type=mp4", "type=m3u8", "ext=mp4", "ext=m3u8", "ext=flv",
                "video/mp4", "video/mp2t", "video/x-flv", "application/vnd.apple.mpegurl",
                "isvideo=1", "videotype=", "mediatype=video", "contenttype=video"};
        for (String k : qHints) if (t.contains(k)) return true;

        // 3) 视频站点域名（网页型链接没有扩展名，只能靠域名）
        String[] sites = {"youtube.com", "youtu.be", "bilibili.com", "b23.tv", "acfun.cn",
                "v.qq.com", "youku.com", "iqiyi.com", "qiyi.com", "mgtv.com", "sohu.com",
                "letv.com", "pptv.com", "1905.com", "ixigua.com", "douyin.com", "tiktok.com",
                "kuaishou.com", "huoshan.com", "vimeo.com", "dailymotion.com", "twitch.tv",
                "netflix.com", "hulu.com", "disneyplus.com", "primevideo.com", "nicovideo.jp",
                "niconico.jp", "cctv.com", "cntv.cn", "m3u8", "video."};
        for (String k : sites) if (host.contains(k)) return true;

        // 4) 路径特征（任意位置，带边界避免误伤 playlist / player 之类）
        String[] paths = {"/video/", "/video?", "/vod/", "/play/", "/movie/", "/film/",
                "/watch", "/live/", "/stream/", "/m3u8", "/hls/", "/dash/", "/embed/",
                "/episode/", "/tv/", "/v/", "/mp4/", "/flv/", "/getvideo", "/videoplay",
                "m3u8", ".mpd", "manifest.mpd"};
        for (String k : paths) if (tail.contains(k)) return true;

        return false;
    }
}
