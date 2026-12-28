package com.htserver;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 开机自启动应用管理。
 *
 * 电视端应用可声明 BOOT_COMPLETED 广播接收器（开机后被系统拉起）。
 * 列表：枚举所有声明了开机广播的已安装应用，标注 开/关；
 * 关闭：
 *   - 有 root：pm disable <pkg>/<receiver> 组件级禁用开机接收器（可逆，不影响手动打开该应用）；
 *   - 无 root：记入黑名单，开机后由 ht-server 尝试 killBackgroundProcesses（能力有限，返回说明）。
 */
public final class AutoStart {
    private static final String PREFS = "ht_autostart";
    private static final String KEY_OFF = "off_list";
    private static final String[] BOOT_ACTIONS = {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "android.intent.action.LOCKED_BOOT_COMPLETED"
    };

    private AutoStart() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 黑名单（逗号分隔包名）。 */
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

    private static boolean hasBootFilter(ActivityInfo ai) {
        if (ai == null || ai.intentFilters == null) return false;
        for (int i = 0; i < ai.intentFilters.length; i++) {
            android.content.IntentFilter f = ai.intentFilters[i];
            if (f == null) continue;
            for (int k = 0; k < BOOT_ACTIONS.length; k++) {
                if (f.hasAction(BOOT_ACTIONS[k])) return true;
            }
        }
        return false;
    }

    private static class Entry {
        String pkg, label;
        boolean third;
        List<String> comps = new ArrayList<String>(); // 开机广播接收器组件名
        int enabledCount;
    }

    private static List<String> bootComponents(PackageManager pm, PackageInfo pi) {
        List<String> out = new ArrayList<String>();
        if (pi == null || pi.receivers == null) return out;
        for (int i = 0; i < pi.receivers.length; i++) {
            ActivityInfo ai = pi.receivers[i];
            if (ai != null && hasBootFilter(ai)) out.add(ai.name);
        }
        return out;
    }

    private static boolean compEnabled(PackageManager pm, String pkg, String cls) {
        try {
            int st = pm.getComponentEnabledSetting(new ComponentName(pkg, cls));
            if (st == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return true;
            if (st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    || st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    || st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) return false;
            // DEFAULT：取 manifest 里的 enabled
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_RECEIVERS);
            if (pi != null && pi.receivers != null) {
                for (int i = 0; i < pi.receivers.length; i++) {
                    if (pi.receivers[i] != null && cls.equals(pi.receivers[i].name)) return pi.receivers[i].enabled;
                }
            }
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    private static List<Entry> collect(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> pis = pm.getInstalledPackages(PackageManager.GET_RECEIVERS);
        String self = ctx.getPackageName();
        List<Entry> out = new ArrayList<Entry>();
        for (int i = 0; i < pis.size(); i++) {
            PackageInfo pi = pis.get(i);
            if (pi == null || pi.packageName == null) continue;
            if (self.equals(pi.packageName)) continue;
            List<String> comps = bootComponents(pm, pi);
            if (comps.isEmpty()) continue;
            Entry e = new Entry();
            e.pkg = pi.packageName;
            ApplicationInfo ai = pi.applicationInfo;
            e.third = ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
            try { e.label = String.valueOf(ai.loadLabel(pm)); } catch (Throwable t) { e.label = pi.packageName; }
            e.comps = comps;
            int en = 0;
            for (int k = 0; k < comps.size(); k++) if (compEnabled(pm, e.pkg, comps.get(k))) en++;
            e.enabledCount = en;
            out.add(e);
        }
        Collections.sort(out, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) {
                if (a.third != b.third) return a.third ? -1 : 1;
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return out;
    }

    /** 自启动应用列表（文本，供 ht遥控/服务端界面解析）。 */
    public static String list(Context ctx) {
        List<Entry> es = collect(ctx);
        List<String> bl = blacklist(ctx);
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
            PackageInfo pi;
            try { pi = pm.getPackageInfo(pkg, PackageManager.GET_RECEIVERS); }
            catch (Throwable t) { sb.append("  ").append(pkg).append(": 未安装\n"); continue; }
            List<String> comps = bootComponents(pm, pi);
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
                // 组件禁用/启用后同步黑名单（防切换回开时仍被黑名单拦截）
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

    private static void updateBlack(Context ctx, String pkg, boolean off) {
        List<String> l = blacklist(ctx);
        l.remove(pkg);
        if (off) l.add(pkg);
        saveBlacklist(ctx, l);
    }

    private static String oneLine(String s) {
        if (s == null) return "[无输出]";
        String t = s.trim().replace('\n', ' ').replace('\r', ' ');
        if (t.length() == 0) return "[无输出]";
        return t.length() > 120 ? t.substring(0, 120) + "…" : t;
    }

    /** 开机后执行：对黑名单包尽力结束进程（无 root 时）。 */
    public static void enforce(Context ctx) {
        List<String> bl = blacklist(ctx);
        if (bl.isEmpty()) return;
        boolean root = Shell.hasRoot();
        for (int i = 0; i < bl.size(); i++) {
            String pkg = bl.get(i);
            try {
                if (root) {
                    // root 下以组件禁用为主，黑名单包若仍有开机接收器则再兜底 force-stop
                    Shell.exec("am force-stop " + pkg, 6000);
                } else {
                    ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                    if (am != null) am.killBackgroundProcesses(pkg);
                }
            } catch (Throwable ignored) {}
        }
        L.i("开机自启黑名单已执行: " + blacklistStr(ctx));
    }
}
