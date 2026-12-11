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
    public static final String DEFAULT_ACTION = "com.osfans.trime.Commit_tasker";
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
            "Trime(已有)", "A|com.osfans.trime.Commit_tasker\nE|s|text|a%TEXT%",
            "Trime2",      "A|com.osfans.trime.Commit_tasker\nE|s|text|%TEXT%",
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
        return new String[]{"Trime(已有)", "Trime2", "ADB输入法"};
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
                ctx.sendBroadcast(i);
                L.i("广播已发出: " + i.getAction());
            }
            return true;
        } catch (Throwable t) {
            L.e("Intent 发送失败: " + t);
            return false;
        }
    }

    /** 输入法上屏广播（兼容旧调用）：优先完整配置串，回退旧三项。 */
    public static boolean commit(Context ctx, String text) {
        if (text == null || text.length() == 0) return false;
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

    /** 播放器广播：用配置好的 Intent 打开视频链接。 */
    public static boolean play(Context ctx, String url) {
        String cfg = Prefs.playerIntentCfg(ctx);
        if (cfg == null || cfg.trim().length() == 0) cfg = DEFAULT_PLAYER_CFG;
        return send(ctx, cfg, url);
    }

    /**
     * 判断文本是否为「网络视频链接」：
     *  1) 必须以 http:// 或 https:// 开头；
     *  2) 路径以常见视频扩展名结尾，或命中常见视频站/流媒体关键字（无扩展名 m3u8 等）。
     */
    public static boolean isWebVideo(String s) {
        if (s == null) return false;
        String t = s.trim().toLowerCase();
        if (!(t.startsWith("http://") || t.startsWith("https://"))) return false;
        String path = t;
        int q = path.indexOf('?'); if (q >= 0) path = path.substring(0, q);
        int h = path.indexOf('#'); if (h >= 0) path = path.substring(0, h);
        String[] exts = {".mp4", ".mkv", ".avi", ".mov", ".flv", ".webm", ".m3u8", ".ts",
                ".rmvb", ".rm", ".wmv", ".mpg", ".mpeg", ".m4v", ".3gp", ".vob", ".m2ts",
                ".ogv", ".mp3", ".m4a"};
        for (String e : exts) if (path.endsWith(e)) return true;
        String[] keys = {"youtube.com/watch", "youtu.be/", "bilibili.com/video", "b23.tv/",
                "v.qq.com", "youku.com/video", "ixigua.com", "douyin.com/video",
                "/video/", "m3u8", ".mp4?", ".mkv?"};
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }
}
