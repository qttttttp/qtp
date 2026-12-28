package com.htserver;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 开机自启动应用管理。
 *
 * 电视端应用可声明 BOOT_COMPLETED 广播接收器（开机后被系统拉起）。
 * 列表：用 PackageManager.queryBroadcastReceivers 枚举所有声明了开机广播的应用（含已禁用的，flags 0x200），标注 开/关；
 * 关闭：
 *   - 有 root：pm disable <pkg>/<receiver> 组件级禁用开机接收器（可逆，不影响手动打开该应用）；
 *   - 无 root：记入黑名单，开机后由 ht-server 尝试结束其后台进程（能力有限，返回说明）。
 */
public final class AutoStart {
    private static final String PREFS = "ht_autostart";
    private static final String KEY_OFF = "off_list";
    private static final String[] BOOT_ACTIONS = {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "android.intent.action.LOCKED_BOOT_COMPLETED"
    };
    /** PackageManager.MATCH_DISABLED_COMPONENTS（部分 SDK 未公开该常量，用数值）。 */
    private static final int MATCH_DISABLED = 0x00000200;

    private AutoStart() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String blacklistStr(Context c) {
        return sp(c).getString(KEY_OFF, "");
    }

    private static List<String> blacklist(Context c) {
        List<String> out = new ArrayList<String>();
        String raw = blacklistStr(c);
        if (raw == null || raw.length() == 0) return out;
        String[] ps = raw.split(",");
        for (int i = 0; i < ps.length; i++) {
            String s = ps[i].trim();
            if (s.length() > 0) out.add(s);
        }
        return out;
    }

    private static void saveBlacklist(Context c, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (sb.length() > 0) sb.append(',');
            sb.append(list.get(i));
        }
        sp(c).edit().putString(KEY_OFF, sb.toString()).commit();
    }

    private static boolean isBlack(Context c, String pkg) {
        List<String> l = blacklist(c);
        for (int i = 0; i < l.size(); i++) if (l.get(i).equals(pkg)) return true;
        return false;
    }

    private static void updateBlack(Context c, String pkg, boolean off) {
        List<String> l = blacklist(c);
        l.remove(pkg);
        if (off) l.add(pkg);
        saveBlacklist(c, l);
    }

    private static boolean compEnabled(PackageManager pm, String pkg, String cls) {
        try {
            int st = pm.getComponentEnabledSetting(new ComponentName(pkg, cls));
            if (st == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return true;
            if (st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    || st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    || st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) return false;
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 某包内所有声明开机广播的接收器组件名（含已禁用组件）。 */
    private static List<String> bootComponentsOf(PackageManager pm, String pkg) {
        List<String> out = new ArrayList<String>();
        for (int a = 0; a < BOOT_ACTIONS.length; a++) {
            List<ResolveInfo> ris = null;
            try { ris = pm.queryBroadcastReceivers(new Intent(BOOT_ACTIONS[a]), MATCH_DISABLED); }
            catch (Throwable ignored) {}
            if (ris == null) continue;
            for (int i = 0; i < ris.size(); i++) {
                ResolveInfo ri = ris.get(i);
                ActivityInfo ai = ri == null ? null : ri.activityInfo;
                if (ai == null || ai.packageName == null) continue;
                if (!pkg.equals(ai.packageName)) continue;
                if (!out.contains(ai.name)) out.add(ai.name);
            }
        }
        return out;
    }

    private static class Entry {
        String pkg, label;
        boolean third;
        List<String> comps = new ArrayList<String>();
        int enabledCount;
    }

    private static void addForAction(PackageManager pm, String action,
                                     Map<String, Entry> map, String self) {
        List<ResolveInfo> ris = null;
        try { ris = pm.queryBroadcastReceivers(new Intent(action), MATCH_DISABLED); }
        catch (Throwable ignored) {}
        if (ris == null) return;
        for (int i = 0; i < ris.size(); i++) {
            ResolveInfo ri = ris.get(i);
            ActivityInfo ai = ri == null ? null : ri.activityInfo;
            if (ai == null || ai.packageName == null) continue;
            String pkg = ai.packageName;
            if (self.equals(pkg)) continue;
            Entry e = map.get(pkg);
            if (e == null) {
                e = new Entry();
                e.pkg = pkg;
                try {
                    ApplicationInfo app = pm.getApplicationInfo(pkg, 0);
                    e.third = (app.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
                    e.label = String.valueOf(app.loadLabel(pm));
                } catch (Throwable t) {
                    e.third = true;
                    e.label = pkg;
                }
                map.put(pkg, e);
            }
            if (ai.name != null && !e.comps.contains(ai.name)) e.comps.add(ai.name);
        }
    }

    private static List<Entry> collect(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        String self = ctx.getPackageName();
        Map<String, Entry> map = new LinkedHashMap<String, Entry>();
        for (int a = 0; a < BOOT_ACTIONS.length; a++) addForAction(pm, BOOT_ACTIONS[a], map, self);
        List<Entry> out = new ArrayList<Entry>(map.values());
        for (int i = 0; i < out.size(); i++) {
            Entry e = out.get(i);
            int en = 0;
            for (int k = 0; k < e.comps.size(); k++) {
                if (compEnabled(pm, e.pkg, e.comps.get(k))) en++;
            }
            e.enabledCount = en;
        }
        Collections.sort(out, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) {
                if (a.third != b.third) return a.third ? -1 : 1;
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return out;
    }

    /** 自启动应用列表（文本，供 ht遥控/服务端界面解析）。每行: 开/关 TAB 包名 TAB 名称 */
    public static String list(Context ctx) {
        List<Entry> es = collect(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("== 自启动应用 ").append(es.size()).append(" 个  root=")
                .append(Shell.hasRoot() ? 1 : 0).append(" ==\n");
        for (int i = 0; i < es.size(); i++) {
            Entry e = es.get(i);
            boolean on = e.enabledCount > 0 && !isBlack(ctx, e.pkg);
            sb.append(on ? "开" : "关").append('\t').append(e.pkg).append('\t').append(e.label).append('\n');
        }
        sb.append("== 用法: ~自启动开关~ pkgs=包名1,包名2;on=0|1 ==");
        return sb.toString();
    }

    /** 开关自启动：arg = pkgs=p1,p2;on=0|1 */
    public static String set(Context ctx, String arg) {
        String a = arg == null ? "" : arg.trim();
        String pk = "", on = "";
        String[] parts = a.split(";");
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i].trim();
            if (s.startsWith("pkgs=")) pk = s.substring(5).trim();
            else if (s.startsWith("on=")) on = s.substring(3).trim();
        }
        if (pk.length() == 0 || on.length() == 0) return "ERR: 用法 ~自启动开关~ pkgs=包名;on=0|1";
        boolean wantOn = "1".equals(on);
        PackageManager pm = ctx.getPackageManager();
        boolean root = Shell.hasRoot();
        StringBuilder sb = new StringBuilder();
        String[] pkgs = pk.split(",");
        for (int i = 0; i < pkgs.length; i++) {
            String pkg = pkgs[i].trim();
            if (pkg.length() == 0) continue;
            List<String> comps = bootComponentsOf(pm, pkg);
            if (comps.isEmpty()) { sb.append("  ").append(pkg).append(": 无开机广播接收器\n"); continue; }
            if (root) {
                int okc = 0;
                for (int k = 0; k < comps.size(); k++) {
                    String cmd = (wantOn ? "pm enable " : "pm disable ") + pkg + "/" + comps.get(k);
                    String r = Shell.exec(cmd, 8000);
                    boolean ok = r != null && !r.contains("Exception") && !r.contains("Error");
                    if (ok) okc++;
                    sb.append("  ").append(cmd).append(" → ").append(oneLine(r)).append('\n');
                }
                updateBlack(ctx, pkg, !wantOn);
                sb.append("  ").append(pkg).append(wantOn ? " 自启动已开启" : " 自启动已关闭")
                        .append("（").append(okc).append('/').append(comps.size()).append(" 个接收器）\n");
            } else {
                updateBlack(ctx, pkg, !wantOn);
                if (!wantOn) try {
                    ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                    if (am != null) am.killBackgroundProcesses(pkg);
                } catch (Throwable ignored) {}
                sb.append("  ").append(pkg).append(wantOn ? " 已移出黑名单" : " 已记入黑名单并尝试结束进程")
                        .append("（无 root：仅能在开机后尝试结束，不能禁用接收器）\n");
            }
        }
        return "OK(自启动开关 on=" + (wantOn ? 1 : 0) + (root ? " root" : " 无root") + ")\n" + sb.toString();
    }

    private static String oneLine(String s) {
        if (s == null) return "[无输出]";
        String t = s.trim().replace('\n', ' ').replace('\r', ' ');
        if (t.length() == 0) return "[无输出]";
        return t.length() > 120 ? t.substring(0, 120) + "…" : t;
    }

    /** 开机后执行：对黑名单包尽力结束进程 / force-stop（root 时）。 */
    public static void enforce(Context ctx) {
        List<String> bl = blacklist(ctx);
        if (bl.isEmpty()) return;
        boolean root = Shell.hasRoot();
        for (int i = 0; i < bl.size(); i++) {
            String pkg = bl.get(i);
            try {
                if (root) Shell.exec("am force-stop " + pkg, 6000);
                else {
                    ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                    if (am != null) am.killBackgroundProcesses(pkg);
                }
            } catch (Throwable ignored) {}
        }
        L.i("开机自启黑名单已执行: " + blacklistStr(ctx));
    }
}
