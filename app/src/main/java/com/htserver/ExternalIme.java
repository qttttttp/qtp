package com.htserver;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/**
 * 第三方输入法广播上屏通道（Tasker 式，无需 root）。
 * 默认例：同文/Trime 的 com.osfans.trime.Commit_tasker，extra "text" = "a"+文字。
 *
 * 支持两种配置：
 *  1) 新：完整 Intent 配置串（Prefs.extIntentCfg），可含 action/package/多个 category/
 *     flags/多条 extra（含类型），值中的 %TEXT% 在发送时替换为实际文字。
 *  2) 旧：action + 单个 extra key + 前缀（无extIntentCfg 时回退）。
 *
 * 配置串序列化格式（每行一条，"|" 分隔，值可含 %TEXT% 占位符）：
 *   A|<action>
 *   PKG|<package>            （可选，指定接收包名）
 *   CAT|<category>           （可多行，多个分类）
 *   FLAG|<intFlags>          （可选，十进制 Intent flags）
 *   DATA|<uri>               （可选，setData）
 *   TYPE|<mimeType>          （可选，setType）
 *   E|<类型>|<key>|<值>       （可多行；类型 s/i/l/b/f = String/int/long/bool/float）
 * 值里的 %TEXT% 会替换为本次要发送的文字；没有占位符则原样发送（固定值参数）。
 * 通道：0=仅内置输入法 1=第三方广播 2=两者都发。
 */
public final class ExternalIme {
    public static final String DEFAULT_ACTION = "com.osfans.trime.Commit_tasker";
    public static final String DEFAULT_EXTRA = "text";
    public static final String DEFAULT_PREFIX = "a";

    /** 默认完整配置串：Trime 协议，text = "a"+文字。 */
    public static final String DEFAULT_CFG =
            "A|" + DEFAULT_ACTION + "\nE|s|" + DEFAULT_EXTRA + "|" + DEFAULT_PREFIX + "%TEXT%";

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
            else if ("PKG".equals(k)) c.pkg = p.length > 1 ? p[1].trim() : "";
            else if ("CAT".equals(k)) { if (p.length > 1 && p[1].trim().length() > 0) c.cats.add(p[1].trim()); }
            else if ("FLAG".equals(k)) {
                try { c.flags = Integer.decode(p[1].trim()); } catch (Throwable ignored) {}
            }
            else if ("DATA".equals(k)) c.data = p.length > 1 ? p[1].trim() : "";
            else if ("TYPE".equals(k)) c.type = p.length > 1 ? p[1].trim() : "";
            else if ("E".equals(k) && p.length >= 4) {
                char t = p[1].trim().length() > 0 ? p[1].trim().charAt(0) : 's';
                String key = p[2].trim();
                String val = p[3]; // 值保留原样（含前导/尾随空格、%TEXT%）
                if (key.length() > 0) c.extras.add(new Extra(t, key, val));
            }
        }
        return c;
    }

    /** 发送文字给第三方输入法上屏。返回是否成功发出广播。 */
    public static boolean commit(Context ctx, String text) {
        if (text == null || text.length() == 0) return false;
        try {
            String cfg = Prefs.extIntentCfg(ctx);
            if (cfg != null && cfg.trim().length() > 0) {
                return commitFull(ctx, cfg, text);
            }
            // 回退旧配置：action + 单 extra + 前缀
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

    private static boolean commitFull(Context ctx, String cfg, String text) {
        Config c = parseConfig(cfg);
        String action = c.hasAction ? c.action : DEFAULT_ACTION;
        Intent i = new Intent(action);
        if (c.pkg.length() > 0) i.setPackage(c.pkg);
        for (String cat : c.cats) i.addCategory(cat);
        if (c.flags != 0) i.addFlags(c.flags);
        if (c.data.length() > 0) {
            try { i.setData(Uri.parse(c.data)); } catch (Throwable ignored) {}
        }
        if (c.type.length() > 0) i.setType(c.type);

        boolean textCarried = false;
        for (Extra e : c.extras) {
            String val = e.val.replace("%TEXT%", text);
            if (e.val.contains("%TEXT%")) textCarried = true;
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
                // 数值/布尔解析失败：退化为字符串，保证不因一个参数丢掉整条广播
                i.putExtra(e.key, val);
                L.w("extra " + e.key + " 按 " + e.type + " 解析失败，改用字符串: " + t);
            }
        }
        ctx.sendBroadcast(i);
        L.i("第三方输入法广播: " + action + " extras=" + c.extras.size()
                + (textCarried ? " (含文字 " + text + ")" : " (无%TEXT%，纯参数广播)"));
        return true;
    }
}
