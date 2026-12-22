package com.htserver;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 预装应用批量卸载 + 后台保活/自启动加固。
 *
 * 能力来源：
 *   root（Magisk/su）→ pm uninstall/disable + 写 /data/adb/service.d 开机脚本 + 动厂商管控包；
 *   无 root         → 只能读列表、生成 adb 命令脚本供外部执行、打开厂商自启设置页。
 *
 * 安全约束：
 *   DebloatWhitelist.PROTECT 无论 force 与否一律拒绝；
 *   白名单内条目默认跳过，force=1 才放行（PROTECT 除外）。
 *
 * 参数格式（命令行里 k=v 用 ; 分隔）：
 *   候选列表   ~预装卸载候选~ sel=auto;kw=xx;all=0
 *   卸载       ~预装卸载~ pkgs=a,b,c;sel=auto;force=0;mode=uninstall|disable;dry=1
 *   恢复       ~预装恢复~ pkgs=a,b;mode=install|enable
 *   加固       ~保活加固~ pkgs=com.htserver;boot=1;magisk=0;vendor=0
 *   adb脚本    ~卸载脚本~ pkgs=a,b,c;mode=uninstall|disable
 *   状态       ~保活状态~
 */
public final class Debloater {

    private final Context ctx;

    /** 开机脚本落点（root）。 */
    public static final String SERVICE_D = "/data/adb/service.d";
    public static final String GUARD_SH = "ht_debloat_guard.sh";
    public static final String KEEPALIVE_SH = "ht_keepalive.sh";

    public Debloater(Context c) {
        this.ctx = c;
    }

    /* ============================ 参数解析 ============================ */

    /** 解析 k=v;k=v 形式的参数串。 */
    static Map<String, String> parseArgs(String arg) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (arg == null) return m;
        String[] parts = arg.split(";");
        for (String p : parts) {
            if (p == null) continue;
            String s = p.trim();
            if (s.length() == 0) continue;
            int eq = s.indexOf('=');
            if (eq < 0) {
                m.put(s.toLowerCase(Locale.US), "1");
            } else {
                m.put(s.substring(0, eq).trim().toLowerCase(Locale.US), s.substring(eq + 1).trim());
            }
        }
        return m;
    }

    static boolean flag(Map<String, String> m, String k) {
        String v = m.get(k);
        if (v == null) return false;
        v = v.trim().toLowerCase(Locale.US);
        return "1".equals(v) || "true".equals(v) || "yes".equals(v) || "on".equals(v);
    }

    static String str(Map<String, String> m, String k, String dft) {
        String v = m.get(k);
        return v == null || v.length() == 0 ? dft : v;
    }

    /** pkgs=a,b,c → List，去空白去重。 */
    static List<String> pkgList(String raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null) return out;
        Set<String> seen = new LinkedHashSet<String>();
        String[] arr = raw.split("[,，\\s]+");
        for (String a : arr) {
            if (a == null) continue;
            String s = a.trim();
            if (s.length() == 0) continue;
            if (seen.add(s)) out.add(s);
        }
        return out;
    }

    /* ============================ 包信息 ============================ */

    /** 已安装包的元信息（用于候选与展示）。 */
    static final class PkgInfo {
        String pkg;
        String label;
        boolean system;
        boolean enabled;
        long size;

        String line(boolean whitelisted) {
            StringBuilder sb = new StringBuilder();
            sb.append(whitelisted ? "[保留] " : "[可卸] ");
            sb.append(label == null || label.length() == 0 ? pkg : label);
            sb.append("  ").append(pkg);
            if (!enabled) sb.append("  (已禁用)");
            if (size > 0) sb.append("  ").append(human(size));
            return sb.toString();
        }
    }

    static String human(long b) {
        if (b < 1024L) return b + "B";
        if (b < 1024L * 1024L) return String.format(Locale.US, "%.0fKB", b / 1024.0);
        return String.format(Locale.US, "%.1fMB", b / 1048576.0);
    }

    /** 收集已安装包，含系统应用与禁用状态。 */
    List<PkgInfo> installed() {
        List<PkgInfo> out = new ArrayList<PkgInfo>();
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> list;
        try {
            list = pm.getInstalledPackages(0);
        } catch (Throwable t) {
            return out;
        }
        for (PackageInfo pi : list) {
            if (pi == null || pi.applicationInfo == null) continue;
            ApplicationInfo ai = pi.applicationInfo;
            PkgInfo p = new PkgInfo();
            p.pkg = pi.packageName;
            boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    || (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            p.system = sys;
            p.enabled = ai.enabled;
            String apk = ai.sourceDir;
            if (apk != null) {
                try {
                    p.size = new File(apk).length();
                } catch (Throwable ignored) {
                }
            }
            try {
                CharSequence cs = pm.getApplicationLabel(ai);
                p.label = cs == null ? "" : cs.toString();
            } catch (Throwable ignored) {
                p.label = "";
            }
            out.add(p);
        }
        Collections.sort(out, new Comparator<PkgInfo>() {
            @Override
            public int compare(PkgInfo a, PkgInfo b) {
                String x = (a.label == null ? a.pkg : a.label);
                String y = (b.label == null ? b.pkg : b.label);
                int c = x.compareToIgnoreCase(y);
                return c != 0 ? c : a.pkg.compareToIgnoreCase(b.pkg);
            }
        });
        return out;
    }

    /* ============================ 候选列表 ============================ */

    /**
     * 生成卸载候选。
     *   sel   白名单机型族，默认 auto
     *   kw    关键字过滤（名称/包名）
     *   all   1=不限厂商前缀，把全部非白名单系统应用都列进来
     *   only  1=只列可卸项（默认 0，保留项也列出便于核对）
     */
    public String candidates(String arg) {
        Map<String, String> m = parseArgs(arg);
        String sel = str(m, "sel", "auto");
        String kw = str(m, "kw", "").toLowerCase(Locale.US);
        boolean all = flag(m, "all");
        boolean only = flag(m, "only");
        Set<String> wl = DebloatWhitelist.whitelist(sel);

        List<PkgInfo> allPkgs = installed();
        List<String> keep = new ArrayList<String>();
        List<String> drop = new ArrayList<String>();
        long dropBytes = 0;
        for (PkgInfo p : allPkgs) {
            if (!p.system) continue;                       // 只看预装/系统
            if (kw.length() > 0
                    && !p.pkg.toLowerCase(Locale.US).contains(kw)
                    && !(p.label != null && p.label.toLowerCase(Locale.US).contains(kw))) continue;
            boolean white = false;
            for (String s : wl) {
                if (s.equalsIgnoreCase(p.pkg)) {
                    white = true;
                    break;
                }
            }
            if (!white && !all && !DebloatWhitelist.looksLikeVendorApp(p.pkg)) {
                continue;
            }
            if (white) {
                keep.add(p.line(true));
            } else {
                drop.add(p.line(false));
                dropBytes += p.size;
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("== 预装卸载候选  机型族=")
                .append(DebloatWhitelist.familyLabel(sel))
                .append("  白名单=").append(wl.size()).append(" 项 ==\n");
        sb.append("设备: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                .append("  API ").append(Build.VERSION.SDK_INT).append('\n');
        sb.append("-- 可卸 ").append(drop.size()).append(" 项，共 ")
                .append(human(dropBytes)).append(" --\n");
        for (String s : drop) sb.append(s).append('\n');
        if (!only) {
            sb.append("-- 白名单保留 ").append(keep.size()).append(" 项 --\n");
            for (String s : keep) sb.append(s).append('\n');
        }
        sb.append("== 用法: ~预装卸载~ pkgs=包名1,包名2;sel=").append(sel)
                .append(";mode=uninstall;dry=1 ==");
        return sb.toString();
    }

    /* ============================ 能力判断 ============================ */

    public boolean hasRoot() {
        return Shell.hasRoot();
    }

    private String sh(String cmd, long timeoutMs) {
        return Shell.exec(cmd, timeoutMs);
    }

    /* ============================ 卸载执行 ============================ */

    /**
     * 批量卸载/禁用。
     *   pkgs   包名列表（逗号分隔）
     *   mode   uninstall（默认）| disable
     *   force  1=连白名单也卸（PROTECT 仍拦）
     *   dry    1=只演算不执行
     *   guard  1=同时把已卸项写进开机守护脚本（默认 1，需 root）
     */
    public String uninstall(String arg) {
        Map<String, String> m = parseArgs(arg);
        String sel = str(m, "sel", "auto");
        List<String> pkgs = pkgList(m.get("pkgs"));
        if (pkgs.isEmpty()) return "ERR: 缺少 pkgs= （用 ~预装卸载候选~ 查看可卸包名）";
        String mode = str(m, "mode", "uninstall").toLowerCase(Locale.US);
        boolean isUninstall = !"disable".equals(mode);
        boolean force = flag(m, "force");
        boolean dry = flag(m, "dry");
        boolean guard = !m.containsKey("guard") || flag(m, "guard");

        StringBuilder sb = new StringBuilder();
        sb.append(dry ? "== 演算模式（未执行） ==\n" : "== 开始卸载 ==\n");
        sb.append("mode=").append(isUninstall ? "uninstall(--user 0)" : "disable")
                .append("  force=").append(force ? 1 : 0)
                .append("  root=").append(hasRoot() ? 1 : 0).append('\n');

        List<String> done = new ArrayList<String>();
        List<String> skipped = new ArrayList<String>();
        int okCnt = 0, failCnt = 0;

        for (String pkg : pkgs) {
            if (DebloatWhitelist.isProtected(pkg)) {
                skipped.add(pkg + "  [硬保护，拒绝]");
                continue;
            }
            if (!force && DebloatWhitelist.isWhitelisted(pkg, sel)) {
                skipped.add(pkg + "  [白名单，需 force=1]");
                continue;
            }
            String cmd = isUninstall
                    ? "pm uninstall --user 0 " + pkg
                    : "pm disable-user --user 0 " + pkg;
            if (dry) {
                sb.append("  [演算] ").append(cmd).append('\n');
                continue;
            }
            String r = sh(cmd, 25000);
            String rr = r == null ? "" : r.trim();
            boolean ok = rr.toLowerCase(Locale.US).contains("success");
            if (ok) {
                okCnt++;
                done.add(pkg);
                sb.append("  OK   ").append(pkg).append('\n');
            } else {
                failCnt++;
                if (rr.length() == 0) rr = "[无输出]";
                sb.append("  FAIL ").append(pkg).append("  → ")
                        .append(rr.replace('\n', ' ')).append('\n');
            }
        }

        sb.append("-- 成功 ").append(okCnt).append(" / 失败 ").append(failCnt)
                .append(" / 跳过 ").append(skipped.size()).append(" --\n");
        for (String s : skipped) sb.append("  跳过 ").append(s).append('\n');

        if (!dry && guard && !done.isEmpty()) {
            sb.append(writeGuard(done, sel)).append('\n');
        }
        if (!hasRoot()) {
            sb.append("提示: 当前无 root，pm uninstall 对系统应用通常失败。")
                    .append("可用 ~卸载脚本~ 生成 adb 脚本。\n");
        }
        return sb.toString();
    }

    /* ============================ 恢复 ============================ */

    /**
     * 恢复已卸载/禁用项。
     *   pkgs  包名列表
     *   mode  install（cmd package install-existing）| enable（pm enable）
     */
    public String restore(String arg) {
        Map<String, String> m = parseArgs(arg);
        List<String> pkgs = pkgList(m.get("pkgs"));
        if (pkgs.isEmpty()) return "ERR: 缺少 pkgs=";
        String mode = str(m, "mode", "install").toLowerCase(Locale.US);
        boolean isInstall = !"enable".equals(mode);
        StringBuilder sb = new StringBuilder();
        sb.append("== 恢复 mode=").append(isInstall ? "install-existing" : "enable").append(" ==\n");
        int ok = 0, fail = 0;
        for (String pkg : pkgs) {
            String cmd = isInstall
                    ? "cmd package install-existing " + pkg
                    : "pm enable " + pkg;
            String r = sh(cmd, 25000);
            String rr = r == null ? "" : r.trim().toLowerCase(Locale.US);
            boolean good = rr.contains("installed for user") || rr.contains("success")
                    || rr.contains("new state: enabled") || rr.length() == 0;
            if (good) {
                ok++;
                sb.append("  OK   ").append(pkg).append('\n');
            } else {
                fail++;
                sb.append("  FAIL ").append(pkg).append("  → ")
                        .append(rr.length() == 0 ? "[无输出]" : rr.replace('\n', ' ')).append('\n');
            }
        }
        sb.append("-- 成功 ").append(ok).append(" / 失败 ").append(fail).append(" --\n");
        if (hasRoot()) sb.append(removeGuardEntries(pkgs));
        return sb.toString();
    }

    /* ============================ 开机守护脚本（root） ============================ */

    private static final String GUARD_MARK = "# ht-debloat-guard v1";

    /**
     * 写/追加开机守护：每次开机重新执行 pm uninstall --user 0，
     * 防止系统 OTA 或恢复出厂后预装回流。幂等：已记录过的包不重复写。
     */
    private String writeGuard(List<String> pkgs, String sel) {
        if (!hasRoot()) return "guard: 无 root，跳过写入";
        String path = SERVICE_D + "/" + GUARD_SH;
        StringBuilder existing = new StringBuilder();
        String cur = sh("cat " + path + " 2>/dev/null", 8000);
        if (cur != null) existing.append(cur);
        Set<String> already = new LinkedHashSet<String>();
        for (String line : existing.toString().split("\n")) {
            int i = line.indexOf("pm uninstall --user 0 ");
            if (i >= 0) {
                String p = line.substring(i + "pm uninstall --user 0 ".length()).trim();
                if (p.length() > 0) already.add(p);
            }
        }
        List<String> toAdd = new ArrayList<String>();
        for (String p : pkgs) {
            if (!already.contains(p)) toAdd.add(p);
        }
        if (toAdd.isEmpty() && existing.length() > 0) {
            return "guard: 无需新增（已在 " + path + "）";
        }
        StringBuilder script = new StringBuilder();
        if (existing.length() == 0) {
            script.append("#!/system/bin/sh\n");
            script.append(GUARD_MARK).append('\n');
            script.append("# 预装卸载固化：开机后确保这些包保持卸载态\n");
            script.append("until [ \"$(getprop sys.boot_completed)\" = \"1\" ]; do sleep 3; done\n");
            script.append("sleep 25\n");
        } else {
            script.append(existing.toString());
            if (!existing.toString().endsWith("\n")) script.append('\n');
        }
        for (String p : toAdd) {
            script.append("pm uninstall --user 0 ").append(p).append(" >/dev/null 2>&1\n");
        }
        script.append("exit 0\n");
        String b64 = Base64B64.encode(script.toString());
        String cmd = "echo '" + b64 + "' | base64 -d > " + path
                + "; chmod 755 " + path + "; ls -l " + path;
        String r = sh(cmd, 15000);
        return "guard: 写入 " + path + " (" + toAdd.size() + " 项新增) → "
                + (r == null ? "[无输出]" : r.trim().replace('\n', ' '));
    }

    /** 从守护脚本里移除某些包（恢复时调用）。 */
    private String removeGuardEntries(List<String> pkgs) {
        String path = SERVICE_D + "/" + GUARD_SH;
        String cur = sh("cat " + path + " 2>/dev/null", 8000);
        if (cur == null || cur.trim().length() == 0) return "guard: 无脚本，跳过清理";
        StringBuilder keep = new StringBuilder();
        int removed = 0;
        for (String line : cur.split("\n")) {
            boolean hit = false;
            for (String p : pkgs) {
                if (line.trim().equals("pm uninstall --user 0 " + p)
                        || line.trim().startsWith("pm uninstall --user 0 " + p + " ")) {
                    hit = true;
                    removed++;
                    break;
                }
            }
            if (!hit && line.length() > 0) keep.append(line).append('\n');
        }
        if (removed == 0) return "guard: 无需清理";
        String b64 = Base64B64.encode(keep.toString());
        sh("echo '" + b64 + "' | base64 -d > " + path + "; chmod 755 " + path, 15000);
        return "guard: 已移除 " + removed + " 行";
    }

    /* ============================ 保活 / 自启动加固 ============================ */

    /**
     * root 侧保活加固。按需分项执行，每项都实测回读。
     *   pkg    目标包名，默认 com.htserver
     *   boot   1=写 Magisk 开机自启脚本（默认 1）
     *   magisk 1=写 Magisk 模块屏蔽厂商省电管控（默认 0，需重启生效）
     *   vendor 1=禁用厂商省电/冻结服务包（默认 1，只做安全白名单内的）
     *   fixed  1=应用固定（vivo/OPPO 需要）默认 1
     */
    public String keepAlive(String arg) {
        Map<String, String> m = parseArgs(arg);
        String pkg = str(m, "pkg", ctx.getPackageName());
        boolean boot = !m.containsKey("boot") || flag(m, "boot");
        boolean magisk = flag(m, "magisk");
        boolean vendor = !m.containsKey("vendor") || flag(m, "vendor");
        boolean fixed = !m.containsKey("fixed") || flag(m, "fixed");

        StringBuilder sb = new StringBuilder();
        sb.append("== 保活加固 pkg=").append(pkg)
                .append("  root=").append(hasRoot() ? 1 : 0).append(" ==\n");
        if (!hasRoot()) {
            sb.append("ERR: 无 root，保活加固只能提示：\n")
                    .append("  1) 设置 → 电池 → 应用启动管理 → 本应用：手动管理 + 允许自启动/关联启动/后台活动\n")
                    .append("  2) 最近任务里下拉/长按本应用加锁\n")
                    .append("  3) 开发者选项 → 不保留活动 关闭\n");
            return sb.toString();
        }

        // 1) Doze 白名单
        String r = sh("dumpsys deviceidle whitelist +" + pkg, 12000);
        sb.append("1) Doze 白名单: ").append(oneLine(r)).append('\n');
        String chk = sh("dumpsys deviceidle whitelist", 12000);
        sb.append("   回读: ").append(chk != null && chk.contains(pkg) ? "已列入" : "未列入").append('\n');

        // 2) appops 后台运行
        sh("cmd appops set " + pkg + " RUN_IN_BACKGROUND allow", 8000);
        sh("cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow", 8000);
        sh("cmd appops set " + pkg + " WAKE_LOCK allow", 8000);
        String ao = sh("cmd appops get " + pkg + " RUN_ANY_IN_BACKGROUND", 8000);
        sb.append("2) 后台运行 appops: ").append(oneLine(ao)).append('\n');

        // 3) standby bucket
        sh("am set-standby-bucket " + pkg + " active", 8000);
        String sbn = sh("am get-standby-bucket " + pkg, 8000);
        sb.append("3) standby-bucket: ").append(oneLine(sbn)).append('\n');

        // 4) 电池优化豁免（部分机型有）
        sh("cmd deviceidle whitelist +" + pkg, 8000);

        // 5) 固定应用（vivo/OPPO 反杀关键）
        if (fixed) {
            String f1 = sh("am set-fixed-app " + pkg + " true", 8000);
            String f2 = sh("dumpsys activity | grep -i fixed", 8000);
            sb.append("4) 固定应用: ").append(oneLine(f1));
            if (f2 != null && f2.trim().length() > 0) sb.append(" / ").append(oneLine(f2));
            sb.append('\n');
        }

        // 6) 禁用厂商省电管控包（只动白名单里的，避免把系统搞坏）
        if (vendor) {
            String fam = DebloatWhitelist.detectFamily();
            List<String> targets = new ArrayList<String>();
            if ("huawei".equals(fam)) {
                targets.add("com.huawei.powergenie");
                targets.add("com.huawei.iaware");
            } else if ("xiaomi".equals(fam)) {
                targets.add("com.miui.powerkeeper");
            } else if ("oppo".equals(fam)) {
                targets.add("com.coloros.oppoguardelf");
                targets.add("com.oplus.battery");
            } else if ("vivo".equals(fam)) {
                targets.add("com.vivo.pem");
                targets.add("com.vivo.abe");
            } else if ("samsung".equals(fam)) {
                targets.add("com.samsung.android.lool");
                targets.add("com.samsung.android.sdhms");
            } else if ("meizu".equals(fam)) {
                targets.add("com.meizu.power");
            }
            sb.append("5) 厂商管控包 (").append(DebloatWhitelist.familyLabel(fam)).append("):\n");
            if (targets.isEmpty()) {
                sb.append("   本机型无已知管控包，跳过\n");
            } else {
                for (String t : targets) {
                    String rr = sh("pm disable-user --user 0 " + t, 12000);
                    sb.append("   ").append(t).append(" → ").append(oneLine(rr)).append('\n');
                }
            }
        }

        // 7) Magisk 模块（屏蔽 APK 加载，需重启）
        if (magisk) {
            sb.append("6) Magisk 屏蔽模块: ").append(writeMagiskBlock(pkg)).append('\n');
        }

        // 8) 开机自启脚本
        if (boot) {
            sb.append("7) 开机自启: ").append(writeKeepAliveScript(pkg)).append('\n');
        }
        return sb.toString();
    }

    private static String oneLine(String s) {
        if (s == null) return "[无输出]";
        String t = s.trim().replace('\n', ' ');
        if (t.length() == 0) return "[无输出]";
        return t.length() > 160 ? t.substring(0, 160) + "…" : t;
    }

    /**
     * 写开机自启脚本：等开机完成后拉起本应用，并周期性检查进程存活。
     * 与预装卸载守护分开为两个文件，互不干扰。
     */
    private String writeKeepAliveScript(String pkg) {
        String path = SERVICE_D + "/" + KEEPALIVE_SH;
        StringBuilder s = new StringBuilder();
        s.append("#!/system/bin/sh\n");
        s.append("# ht-keepalive v1  由 ht-server 生成\n");
        s.append("until [ \"$(getprop sys.boot_completed)\" = \"1\" ]; do sleep 3; done\n");
        s.append("sleep 20\n");
        s.append("am start -n ").append(pkg).append("/.MainActivity >/dev/null 2>&1\n");
        s.append("while true; do\n");
        s.append("  if ! pgrep -f ").append(pkg).append(" >/dev/null 2>&1; then\n");
        s.append("    am start -n ").append(pkg).append("/.MainActivity >/dev/null 2>&1\n");
        s.append("  fi\n");
        s.append("  sleep 120\n");
        s.append("done\n");
        String b64 = Base64B64.encode(s.toString());
        String cmd = "mkdir -p " + SERVICE_D + "; echo '" + b64 + "' | base64 -d > " + path
                + "; chmod 755 " + path + "; ls -l " + path;
        String r = sh(cmd, 15000);
        return "写入 " + path + " → " + oneLine(r);
    }

    /** 写 Magisk 模块，把厂商省电管控的 APK 目录用 .replace 盖空（重启生效）。 */
    private String writeMagiskBlock(String pkg) {
        String fam = DebloatWhitelist.detectFamily();
        String mod = "/data/adb/modules/ht_keepalive";
        StringBuilder s = new StringBuilder();
        s.append("mkdir -p ").append(mod).append('\n');
        s.append("printf 'id=ht_keepalive\\nname=ht-server keepalive\\nversion=v1\\n")
                .append("versionCode=1\\nauthor=htserver\\ndescription=block vendor power managers\\n'")
                .append(" > ").append(mod).append("/module.prop\n");
        if ("huawei".equals(fam)) {
            s.append("mkdir -p ").append(mod).append("/system/app/HwPowerGenieEngine3\n");
            s.append("touch ").append(mod).append("/system/app/HwPowerGenieEngine3/.replace\n");
        } else if ("xiaomi".equals(fam)) {
            s.append("mkdir -p ").append(mod).append("/system/app/PowerKeeper\n");
            s.append("touch ").append(mod).append("/system/app/PowerKeeper/.replace\n");
        }
        s.append("echo done\n");
        String r = sh(s.toString(), 20000);
        return "写入 " + mod + " → " + oneLine(r) + "（重启生效）";
    }

    /* ============================ adb 脚本生成（无 root 路径） ============================ */

    /** 生成可直接粘到电脑 adb 执行的脚本。 */
    public String adbScript(String arg) {
        Map<String, String> m = parseArgs(arg);
        List<String> pkgs = pkgList(m.get("pkgs"));
        String mode = str(m, "mode", "uninstall").toLowerCase(Locale.US);
        boolean isUninstall = !"disable".equals(mode);
        if (pkgs.isEmpty()) return "ERR: 缺少 pkgs=";
        String cmdName = isUninstall ? "pm uninstall --user 0 " : "pm disable-user --user 0 ";
        StringBuilder sb = new StringBuilder();
        sb.append("# 生成时间 ").append(new java.util.Date().toString()).append('\n');
        sb.append("# 设备 ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" / API ").append(Build.VERSION.SDK_INT).append('\n');
        sb.append("# 用法: 电脑上 adb connect 本机后，把下面整段保存为 debloat.sh 执行\n");
        sb.append("#!/bin/sh\n");
        sb.append("set -u\n");
        for (String p : pkgs) {
            if (DebloatWhitelist.isProtected(p)) {
                sb.append("# 跳过硬保护 ").append(p).append('\n');
                continue;
            }
            sb.append("adb shell ").append(cmdName).append(p).append('\n');
        }
        sb.append("# 恢复用:\n");
        for (String p : pkgs) {
            if (DebloatWhitelist.isProtected(p)) continue;
            sb.append("# adb shell ").append(isUninstall ? "cmd package install-existing " : "pm enable ")
                    .append(p).append('\n');
        }
        return sb.toString();
    }

    /* ============================ 状态 ============================ */

    /** 当前保活加固状态汇总。 */
    public String status(String arg) {
        String pkg = str(parseArgs(arg), "pkg", ctx.getPackageName());
        StringBuilder sb = new StringBuilder();
        sb.append("== 保活状态 ").append(pkg).append(" ==\n");
        sb.append("root: ").append(hasRoot() ? "有" : "无").append('\n');
        sb.append("机型族: ").append(DebloatWhitelist.familyLabel("auto"))
                .append("  设备: ").append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append('\n');
        String dl = sh("dumpsys deviceidle whitelist", 12000);
        sb.append("Doze 白名单: ").append(dl != null && dl.contains(pkg) ? "已列入" : "未列入").append('\n');
        String ao = sh("cmd appops get " + pkg + " RUN_ANY_IN_BACKGROUND", 8000);
        sb.append("后台运行: ").append(oneLine(ao)).append('\n');
        String sbn = sh("am get-standby-bucket " + pkg, 8000);
        sb.append("standby-bucket: ").append(oneLine(sbn)).append('\n');
        String pid = sh("pidof " + pkg, 8000);
        sb.append("进程: ").append(pid == null || pid.trim().length() == 0
                ? "未运行" : "pid=" + pid.trim()).append('\n');
        String st = sh("cat /proc/" + (pid == null ? "0" : pid.trim().split("\\s+")[0]) + "/stat 2>/dev/null | cut -d' ' -f3", 8000);
        sb.append("进程状态: ").append(oneLine(st))
                .append("  (R/S=正常, D=被冻结)\n");
        String sv = sh("ls -l " + SERVICE_D + "/" + KEEPALIVE_SH + " " + SERVICE_D + "/" + GUARD_SH + " 2>/dev/null", 10000);
        sb.append("开机脚本:\n").append(sv == null ? "  无\n" : sv);
        String md = sh("ls /data/adb/modules/ 2>/dev/null", 8000);
        sb.append("Magisk 模块: ").append(oneLine(md)).append('\n');
        return sb.toString();
    }
}