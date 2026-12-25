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

    /** ★ RECOMMENDED_LIST：当前机型的实测推荐卸载包集合（每次扫描前刷新）。 */
    private Set<String> recommendedForDevice = new LinkedHashSet<String>();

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
    /**
     * 功能分类关键词表：按「一类功能」归组，用来判断卸载风险。
     *
     * <p>判定思路：预装应用要「卸载无任何影响」，前提是本机还有别的应用能承担同样职责。
     * 用包名/显示名的关键词粗分功能类，命中同一类的互为「同类」；
     * 某类在本机只剩 1 个已启用项时，该项判为【独立】。
     *
     * <p>顺序有讲究：越具体的类放越前（音乐播放器优先于泛词"player"），避免被泛词吃掉。
     */
    /* READER_FIX_V2: video 去掉 hwireader、update 补 hwouc、input 收窄、reader 补 hwireader */
    /* RULES_V4: 非功能类黑名单——这些属于诊断/日志/异常分析/反馈工具，
     * 不能当作「某功能的第三方接替」。例如 com.miui.thirdappassistant
     * 包名含 assistant 曾被误判成「语音助手」，导致系统语音助手被推荐卸载。 */
    private static final String[] NOT_A_FEATURE = {
            "thirdappassistant", "thirdpartyassistant", "thirdapp", "bugreport",
            "feedback", "crashreport", "crashmonitor", "logkit", "logtool",
            "logcollect", "diagnostic", "analytics", "perftool", "tracing",
    };

    /** 是否为诊断/日志类工具（不构成功能接替）。 */
    static boolean isNotAFeature(String pkg, String label) {
        String p = pkg == null ? "" : pkg.toLowerCase(Locale.US);
        String l = label == null ? "" : label.toLowerCase(Locale.US);
        for (String w : NOT_A_FEATURE) {
            if (p.contains(w)) return true;
        }
        if (l.contains("异常分析") || l.contains("诊断") || l.contains("日志")) return true;
        return false;
    }

    private static final String[][] CATEGORY_RULES = {
            { "music",    "music,音乐,ting,radio.fm,fmradio,media.audio" },
            { "video",    "video,视频,hwvplayer,hwvideo,media.video,movie,film,tv.player" },
            { "gallery",  "gallery,photo,相册,图库,picture,album,photos" },
            { "camera",   "camera,相机" },
            { "browser",  "browser,浏览器,chrome,webview,ucmobile" },
            { "mail",     "mail,邮箱,email,exchange" },
            { "calendar", "calendar,日历,schedule,todo" },
            { "weather",  "weather,天气,forecast" },
            { "note",     "note,notes,记事,便签,memo,notepad" },
            { "calc",     "calculator,calc,计算器" },
            { "clock",    "clock,时钟,alarm,deskclock,timer" },
            { "filemgr",  "filemanager,文件管理,fileexplorer,xplore" },
            { "input",    "inputmethod,输入法,keyboard,hwime,ime.hw,ime.so,ime.mi,ime.vivo,ime.oppo,ime.samsung" },
            { "store",    "appstore,market,应用市场,appcenter" },
            { "themes",   "theme,主题,wallpaper,壁纸" },
            { "assist",   "personalassistant,voiceassist,vassistant,语音助手,ai.assist,smartassistant" },
            { "backup",   "backup,备份,restore,sync" },
            { "update",   "update,升级,ota,upgrade,hwouc" },
            { "health",   "health,健康,运动,step,fitness" },
            { "payment",  "wallet,钱包,pay" },
            { "game",     "game,游戏,gamecenter,hwgames" },
            { "reader",   "reader,阅读,books,ebook,hwireader" },
            { "news",     "news,新闻,资讯,headlines" },
            { "map",      "map,地图,navigation,导航,amap" },
            { "shopping", "shop,购物,商城,mall" },
    };

    /** 取某个包所属的功能分类键；无法归类返回空串。 */
    static String categoryOf(String pkg, String label) {
        // RULES_V4: 诊断/日志类不算任何功能类
        if (isNotAFeature(pkg, label)) return "";
        String p = pkg == null ? "" : pkg.toLowerCase(Locale.US);
        String l = label == null ? "" : label.toLowerCase(Locale.US);
        for (String[] rule : CATEGORY_RULES) {
            String key = rule[0];
            String[] words = rule[1].split(",");
            for (String w : words) {
                if (w.length() == 0) continue;
                if (p.contains(w) || l.contains(w)) return key;
            }
        }
        return "";
    }

    /** 功能分类的中文名（给客户端友好显示）。 */
    static String categoryLabel(String key) {
        if (key == null || key.length() == 0) return "未归类";
        if ("music".equals(key)) return "音乐播放";
        if ("video".equals(key)) return "视频播放";
        if ("gallery".equals(key)) return "相册图库";
        if ("camera".equals(key)) return "相机";
        if ("browser".equals(key)) return "浏览器";
        if ("mail".equals(key)) return "邮件";
        if ("calendar".equals(key)) return "日历";
        if ("weather".equals(key)) return "天气";
        if ("note".equals(key)) return "记事";
        if ("calc".equals(key)) return "计算器";
        if ("clock".equals(key)) return "时钟闹钟";
        if ("filemgr".equals(key)) return "文件管理";
        if ("input".equals(key)) return "输入法";
        if ("store".equals(key)) return "应用市场";
        if ("themes".equals(key)) return "主题壁纸";
        if ("assist".equals(key)) return "语音助手";
        if ("backup".equals(key)) return "备份同步";
        if ("update".equals(key)) return "系统更新";
        if ("health".equals(key)) return "健康运动";
        if ("payment".equals(key)) return "钱包支付";
        if ("game".equals(key)) return "游戏中心";
        if ("reader".equals(key)) return "阅读";
        if ("news".equals(key)) return "新闻资讯";
        if ("map".equals(key)) return "地图导航";
        if ("shopping".equals(key)) return "购物商城";
        return key;
    }

    /**
     * 判定某个候选包是否「卸载无影响」（本机同类唯一）。
     *
     * <p>规则：
     * <ol>
     *   <li>无法归类的包 → 视为独立。这类多是厂商杂项工具/服务壳，彼此不构成功能替代；</li>
     *   <li>可归类的包 → 统计本机该类「仍启用」的同类应用数（含白名单保留的）；
     *       只有 1 个（就是它自己）→ 独立；≥2 个 → 共存。</li>
     * </ol>
     *
     * <p>统计口径是「全机已安装且启用」，不是「候选列表内」——
     * 因为白名单里的同类应用不参与卸载，但能提供功能兜底。
     */
    /* DECIDE_V3: 按「有第三方接替才卸」的口径重写（旧版方向相反，已废弃） */

    /** 判定结果：默认是否勾选 + 原因 + 功能类名。 */
    static final class Decision {
        boolean check;
        String tag;
        String reason;
        String catLabel;

        Decision(boolean check, String reason, String catLabel) {
            this.check = check;
            this.tag = check ? "选" : "不选";
            this.reason = reason;
            this.catLabel = catLabel;
        }
    }

    /**
     * 决定某个候选应用「默认是否勾选卸载」。
     *
     * <p>口径：
     * <ul>
     *   <li><b>系统应用</b>：只有本机装有<b>第三方同类应用</b>接替时才推荐卸载；
     *       无第三方同类 -> 不选；无法判断功能分类 -> 不选（保守）。</li>
     *   <li><b>第三方应用</b>：能归入已知功能类 -> 不选（可能是用户常用主力）；
     *       无法判断分类 -> 选（多半是残留/无关组件，可清理）。</li>
     * </ul>
     *
     * <p>「同类」只数<b>已启用的第三方应用</b>，不把系统同类算进来——
     * 删掉系统 A 换系统 B 并不减少厂商预装，用户要的是「有第三方能顶上」。
     */
    private Decision decide(PkgInfo target, List<PkgInfo> all) {
        String cat = categoryOf(target.pkg, target.label);
        String catLabel = categoryLabel(cat);

        // ★ RECOMMENDED_LIST：命中当前机型的实测推荐卸载清单 → 直接选（不依赖第三方接替判定）
        if (recommendedForDevice.contains(target.pkg)) {
            return new Decision(true, "机型推荐清单（" + DebloatRecommended.deviceTag() + " 实测可卸）", cat.length() == 0 ? "未归类" : catLabel);
        }

        // 无法判断分类
        if (cat.length() == 0) {
            if (target.system || target.preinstalled) {
                return new Decision(false, "无法判断用途，系统应用保守不选", "未归类");
            }
            return new Decision(true, "无法判断用途，第三方可清理", "未归类");
        }

        // 系统应用：找第三方同类接替
        if (target.system || target.preinstalled) {
            String peer = null;
            for (PkgInfo p : all) {
                // VENDOR_PREINSTALL_V5: 预装件（含 /data 可卸载预装）不算第三方接替方
                if (p.system || p.preinstalled) continue;
                if (!p.enabled) continue;
                if (p.pkg.equalsIgnoreCase(target.pkg)) continue;
                // RULES_V4: 诊断/日志类不能当接替方
                if (isNotAFeature(p.pkg, p.label)) continue;
                if (!cat.equals(categoryOf(p.pkg, p.label))) continue;
                peer = (p.label == null || p.label.length() == 0) ? p.pkg : p.label;
                break;
            }
            if (peer != null) {
                return new Decision(true, "有第三方同类接替（" + peer + "）", catLabel);
            }
            return new Decision(false, "无第三方同类接替", catLabel);
        }

        // 第三方应用：能归类的保留
        return new Decision(false, "第三方应用，保留", catLabel);
    }

    static final class PkgInfo {
        String pkg;
        String label;
        boolean system;
        /** VENDOR_PREINSTALL_V5: 是否厂商预装件（含装在 /data 的可卸载预装）。
         *  小米/华为等把部分预装放在 /data，不带 FLAG_SYSTEM，会被误判成「第三方」，
         *  导致这些预装反而变成其它系统应用的「接替方」。 */
        boolean preinstalled;
        boolean enabled;
        /** WL_VENDOR: 厂商预装件（包名前缀或安装在系统分区），用于候选过滤。
         *  例：com.vmall.client 在 /system/delapp/，不带 com.huawei. 前缀，
         *  只看前缀会被当成 AOSP 原生件而永远进不了候选。 */
        boolean vendorPre;
        long size;

        String line(boolean whitelisted) {
            return lineMarked(whitelisted, null);
        }

        /**
         * 带安全标记的输出行。
         *
         * <p>格式固定：<code>[可卸] 标记 label  空格空格  pkg  [(已禁用)] [  size]</code>
         * 「label 与 pkg 之间是两个空格」是客户端 parseCand 的解析契约；
         * 标记必须紧贴 label 前面、中间不留双空格，否则客户端会把标记当成包名。
         */
        String lineMarked(boolean whitelisted, String mark) {
            StringBuilder sb = new StringBuilder();
            sb.append(whitelisted ? "[保留] " : "[可卸] ");
            if (mark != null && mark.length() > 0) sb.append(mark);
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
            // VENDOR_PREINSTALL_V5: 装在 /data 的厂商预装（可卸载预装）也算预装件。
            // 例：小米画报 com.mfashiongallery.emag、钱包 com.mipay.wallet 都不带 FLAG_SYSTEM，
            // 只靠 flag 判定会把它们当第三方，从而错误地充当其它系统应用的「接替方」。
            // PREINSTALL_V7: 直接传 sourceDir，不用反射
            p.preinstalled = sys
                    || DebloatWhitelist.looksLikeVendorApp(pi.packageName)
                    || DebloatWhitelist.isOemPreinstall(ai.sourceDir, pi.packageName);
            p.enabled = ai.enabled;
            // WL_VENDOR: 单独记录「厂商预装」（不含纯 AOSP 系统件）
            p.vendorPre = DebloatWhitelist.looksLikeVendorApp(pi.packageName)
                    || DebloatWhitelist.isOemPreinstall(ai.sourceDir, pi.packageName);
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
        // ★ RECOMMENDED_LIST：刷新当前机型的推荐卸载包集合
        recommendedForDevice = DebloatRecommended.forDevice();
        // WL_SELECT: PROTECT 是「卸了系统起不来」的硬保护；其余白名单只是建议保留。
        List<PkgInfo> wlProtected = new ArrayList<PkgInfo>();
        List<PkgInfo> wlSoft = new ArrayList<PkgInfo>();
        // ★ DECIDE_V3_LOOP：系统应用与第三方应用都列出来，按 decide() 结果分组
        //   readySys = 系统·有第三方接替（选）
        //   ready3rd = 第三方·未归类（选）
        //   holdSys  = 系统·无接替（不选）
        //   hold3rd  = 第三方·已归类（不选）
        List<PkgInfo> readySys = new ArrayList<PkgInfo>();
        List<PkgInfo> ready3rd = new ArrayList<PkgInfo>();
        List<PkgInfo> holdSys = new ArrayList<PkgInfo>();
        List<PkgInfo> hold3rd = new ArrayList<PkgInfo>();
        Map<PkgInfo, Decision> decMap = new LinkedHashMap<PkgInfo, Decision>();
        long readyBytes = 0, holdBytes = 0;
        for (PkgInfo p : allPkgs) {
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
            // ★ RECOMMENDED_LIST：机型实测可卸清单优先于族白名单（但不能突破 PROTECT 硬保护）
            if (white && recommendedForDevice.contains(p.pkg)
                    && !DebloatWhitelist.isProtected(p.pkg)) {
                white = false;
            }
            if (white) {
                if (DebloatWhitelist.isProtected(p.pkg)) wlProtected.add(p);
                else wlSoft.add(p);
                continue;
            }
            // CAND_V6: 候选只收「预装件」——系统件或厂商预装件（含装在 /data 的可卸预装）。
            // 用户自装的 App（Magisk/Tasker/三方播放器等）不进这个列表，
            // 否则会被「无法判断用途，第三方可清理」规则误推荐卸载。
            boolean preinstallLike = p.system || p.preinstalled;
            if (!preinstallLike && !all) {
                continue;   // 非预装件默认不进候选；all=1 才放开到全部已安装包
            }
            if (p.system && !all && !p.vendorPre) {
                continue;   // 系统件里只看厂商预装件（AOSP 原生件默认不动）
            }
            Decision d = decide(p, allPkgs);
            decMap.put(p, d);
            if (d.check) {
                if (p.system || p.preinstalled) readySys.add(p); else ready3rd.add(p);
                readyBytes += p.size;
            } else {
                if (p.system || p.preinstalled) holdSys.add(p); else hold3rd.add(p);
                holdBytes += p.size;
            }
        }
        Comparator<PkgInfo> bySize = new Comparator<PkgInfo>() {
            @Override public int compare(PkgInfo a, PkgInfo b) {
                return Long.compare(b.size, a.size);
            }
        };
        Collections.sort(readySys, bySize);
        Collections.sort(ready3rd, bySize);
        Collections.sort(holdSys, bySize);
        Collections.sort(hold3rd, bySize);

        StringBuilder sb = new StringBuilder();
        sb.append("== 预装卸载候选  机型族=")
                .append(DebloatWhitelist.familyLabel(sel))
                .append("  白名单=").append(wl.size()).append(" 项 ==\n");
        sb.append("设备: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                .append("  API ").append(Build.VERSION.SDK_INT).append('\n');
        if (!recommendedForDevice.isEmpty()) {
            sb.append("-- 机型推荐卸载清单（")
              .append(DebloatRecommended.deviceTag())
              .append("）：").append(recommendedForDevice.size()).append(" 项 --\n");
        }
        sb.append("-- 候选 ").append(readySys.size() + ready3rd.size()
                + holdSys.size() + hold3rd.size())
                .append(" 项 · 推荐卸载 ").append(readySys.size() + ready3rd.size())
                .append(" 项共 ").append(human(readyBytes))
                .append(" · 默认保留 ").append(holdSys.size() + hold3rd.size())
                .append(" 项共 ").append(human(holdBytes))
                .append(" · 白名单 ").append(wlProtected.size() + wlSoft.size())
                .append(" 项（硬保护 ").append(wlProtected.size())
                .append(" / 可动 ").append(wlSoft.size()).append("）\n");

        // DECIDE_V3_OUT —— 组1：系统应用 · 有第三方同类接替 → 选
        sb.append("-- [选] 系统·有第三方接替 ").append(readySys.size()).append(" 项 --\n");
        for (PkgInfo p : readySys) {
            sb.append(p.lineMarked(false, "【选】"))
              .append("  ").append(decMap.get(p).catLabel)
              .append(" | ").append(decMap.get(p).reason)
              .append('\n');
        }
        // 组2：第三方 · 未归类 → 选
        sb.append("-- [选] 第三方·未归类 ").append(ready3rd.size()).append(" 项 --\n");
        for (PkgInfo p : ready3rd) {
            sb.append(p.lineMarked(false, "【选】"))
              .append("  ").append(decMap.get(p).catLabel)
              .append(" | ").append(decMap.get(p).reason)
              .append('\n');
        }
        // 组3：系统应用 · 无第三方接替 → 不选
        sb.append("-- [不选] 系统·无第三方接替 ").append(holdSys.size()).append(" 项 --\n");
        for (PkgInfo p : holdSys) {
            sb.append(p.lineMarked(false, "【不选】"))
              .append("  ").append(decMap.get(p).catLabel)
              .append(" | ").append(decMap.get(p).reason)
              .append('\n');
        }
        // 组4：第三方 · 已归类 → 不选
        sb.append("-- [不选] 第三方·已归类 ").append(hold3rd.size()).append(" 项 --\n");
        for (PkgInfo p : hold3rd) {
            sb.append(p.lineMarked(false, "【不选】"))
              .append("  ").append(decMap.get(p).catLabel)
              .append(" | ").append(decMap.get(p).reason)
              .append('\n');
        }
        if (true) {  // WL_SELECT: 白名单组恒下发，客户端需要展示可勾选的白名单
            sb.append("-- 白名单·可动（建议保留，可勾选） ")
              .append(wlSoft.size()).append(" 项 --\n");
            for (PkgInfo p : wlSoft) {
                sb.append(p.lineMarked(true, "【白名单】"))
                  .append(" | 白名单项，卸载一般不影响系统启动，可手动勾选")
                  .append('\n');
            }
            sb.append("-- 硬保护·不可卸（卸载会导致系统无法启动） ")
              .append(wlProtected.size()).append(" 项 --\n");
            for (PkgInfo p : wlProtected) {
                sb.append(p.lineMarked(true, "【硬保护】"))
                  .append(" | 卸载会导致系统无法启动，禁止卸载")
                  .append('\n');
            }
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
        // ★ RECOMMENDED_LIST：卸载前也要刷新推荐集合（不靠 candidates 才赋值）
        recommendedForDevice = DebloatRecommended.forDevice();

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
            // ★ RECOMMENDED_LIST：机型实测可卸清单豁免族白名单（PROTECT 已在上面拦掉）
            boolean recommendExempt = recommendedForDevice.contains(pkg);
            // WL_SELECT: 客户端显式勾选的软白名单项直接执行（PROTECT 上面已拦）
            boolean whiteHit = DebloatWhitelist.isWhitelisted(pkg, sel);
            boolean softWhiteExplicit = whiteHit && flag(m, "wlexplicit");
            if (whiteHit && !force && !recommendExempt && !softWhiteExplicit) {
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
            String rl = rr.toLowerCase(Locale.US);
            // pm disable-user 成功输出为 "Package xxx new state: disabled-user"，不含 success
            boolean ok = rl.contains("success") || rl.contains("new state: disabled");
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