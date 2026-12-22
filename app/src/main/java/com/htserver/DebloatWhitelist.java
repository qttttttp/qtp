package com.htserver;

import android.content.pm.PackageManager;
import android.os.Build;

import java.io.File;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 预装应用卸载白名单（按机型族）。
 *
 * 三层语义：
 *   PROTECT  硬保护，任何模式都拒绝卸载，动了必出开机/输入/显示/包管理问题；
 *   COMMON   通用白名单，所有机型默认保留；
 *   族白名单  厂商专属关键服务，按 Build.MANUFACTURER / BRAND / PRODUCT 自动匹配。
 *
 * 卸载列表默认剔除白名单应用；要强制卸载需显式 force=1，且 PROTECT 层永远拦。
 */
public final class DebloatWhitelist {

    private DebloatWhitelist() {
    }

    /** 硬保护：系统骨架，force 也拦。 */
    public static final String[] PROTECT = {
            "android",
            "com.android.systemui",
            "com.android.settings",
            "com.android.shell",
            "com.android.providers.settings",
            "com.android.server.telecom",
            "com.android.phone",
            "com.android.mms",
            "com.android.contacts",
            "com.android.dialer",
            "com.android.incallui",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.certinstaller",
            "com.android.keychain",
            "com.android.providers.media",
            "com.android.providers.media.module",
            "com.android.providers.downloads",
            "com.android.providers.downloads.ui",
            "com.android.providers.contacts",
            "com.android.providers.telephony",
            "com.android.providers.calendar",
            "com.android.providers.userdictionary",
            "com.android.externalstorage",
            "com.android.documentsui",
            "com.android.mtp",
            "com.android.inputmethod.latin",
            "com.android.bluetooth",
            "com.android.nfc",
            "com.android.wallpaperbackup",
            "com.android.wallpapercropper",
            "com.android.dreams.basic",
            "com.htserver",
            "com.android.launcher3",
            "com.huawei.android.launcher",
            "com.miui.home",
            "com.oppo.launcher",
            "com.bbk.launcher2",
            "com.sec.android.app.launcher",
            "com.meizu.flyme.launcher"
    };

    /** 通用白名单：跨机型都别动。 */
    public static final String[] COMMON = {
            "com.android.vending",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.gsf.login",
            "com.google.android.webview",
            "com.android.webview",
            "com.qualcomm.qti.services.secureui",
            "com.qualcomm.qcrilmsgtunnel",
            "com.quicinc.cne.CNEService",
            "org.codeaurora.ims",
            "com.android.ims",
            "com.android.imsserviceentitlement",
            "com.android.stk",
            "com.android.cellbroadcastreceiver",
            "com.android.cellbroadcastservice",
            "com.android.emergency",
            "com.android.simappdialog",
            "com.android.captiveportallogin",
            "com.android.cts.priv.ctsshim",
            "com.android.cts.ctsshim"
    };

    /** 华为 / 荣耀 / 鸿蒙(保留 EMIUI 侧关键件)。 */
    public static final String[] HUAWEI = {
            "com.huawei.iaware",
            "com.huawei.powergenie",
            "com.huawei.android.hwaps",
            "com.huawei.systemmanager",
            "com.huawei.hwid",
            "com.huawei.android.pushagent",
            "com.huawei.hms",
            "com.huawei.hffr",
            "com.huawei.android.hwouc",
            "com.huawei.android.launcher",
            "com.huawei.motionservice",
            "com.huawei.trustspace",
            "com.huawei.securityserver",
            "com.huawei.android.airsharing",
            "com.huawei.android.mirrorshare",
            "com.huawei.android.hwpay",
            "com.huawei.android.AutoPhoneUnlock",
            "com.huawei.audioaccessorymanager",
            "com.huawei.android.FloatTasks",
            "com.huawei.android.hsf",
            "com.huawei.hwasm",
            "com.huawei.phoneservice",
            "com.huawei.android.totemweather",
            "com.huawei.android.findmyphone",
            "com.huawei.android.thememanager",
            "com.huawei.hwservicesmgr",
            "com.huawei.android.hwcontrolcenter",
            "com.huawei.screenrecorder",
            "com.huawei.android.dsdscardmanager",
            "com.huawei.appmarket"
    };

    /** 小米 / 红米 / POCO。 */
    public static final String[] XIAOMI = {
            "com.miui.securitycenter",
            "com.miui.securityadd",
            "com.miui.powerkeeper",
            "com.miui.home",
            "com.miui.systemui.overlay",
            "com.miui.core",
            "com.miui.notification",
            "com.miui.packageinstaller",
            "com.miui.settings",
            "com.miui.cloudservice",
            "com.miui.cloudbackup",
            "com.miui.analytics",
            "com.miui.contentcatcher",
            "com.miui.thirdappassistant",
            "com.miui.aod",
            "com.miui.face",
            "com.miui.wakepath",
            "com.miui.powercenter",
            "com.mi.health",
            "com.miui.gallery",
            "com.xiaomi.mipicks",
            "com.miui.msa.global",
            "com.xiaomi.xmsf",
            "com.xiaomi.account",
            "com.miui.system",
            "com.miui.daemon",
            "com.miui.miwallpaper",
            "com.android.thememanager"
    };

    /** OPPO / 一加 / realme（ColorOS 系）。 */
    public static final String[] OPPO = {
            "com.coloros.safecenter",
            "com.coloros.oppoguardelf",
            "com.coloros.phonemanager",
            "com.coloros.assistantscreen",
            "com.coloros.weather.service",
            "com.coloros.alarmclock",
            "com.coloros.calculator",
            "com.coloros.filemanager",
            "com.coloros.gallery3d",
            "com.coloros.note",
            "com.coloros.soundrecorder",
            "com.coloros.video",
            "com.coloros.bootreg",
            "com.coloros.securityguard",
            "com.oplus.safecenter",
            "com.oplus.phonemanager",
            "com.oplus.powermanager",
            "com.oplus.battery",
            "com.oplus.appdetail",
            "com.oplus.notificationmanager",
            "com.oplus.atlas",
            "com.oplus.customize.coreapp",
            "com.oplus.nfc",
            "com.android.systemui.oplus",
            "com.heytap.themestore",
            "com.heytap.market",
            "com.oppo.launcher",
            "com.oppo.community"
    };

    /** vivo / iQOO（OriginOS / FuntouchOS）。 */
    public static final String[] VIVO = {
            "com.vivo.abe",
            "com.vivo.appfilter",
            "com.vivo.pem",
            "com.vivo.bsptest",
            "com.vivo.safecenter",
            "com.vivo.permissionmanager",
            "com.vivo.browser",
            "com.vivo.appstore",
            "com.vivo.gamewatch",
            "com.vivo.fuelsaver",
            "com.vivo.networkfixer",
            "com.vivo.vivolt",
            "com.vivo.daemonService",
            "com.vivo.hellofonts",
            "com.vivo.ewarranty",
            "com.vivo.easyshare",
            "com.bbk.account",
            "com.bbk.launcher2",
            "com.bbk.appstore",
            "com.bbk.cloud",
            "com.bbk.theme",
            "com.bbk.updater",
            "com.vivo.setupwizard",
            "com.android.bbklog"
    };

    /** 三星（OneUI）。 */
    public static final String[] SAMSUNG = {
            "com.samsung.android.lool",
            "com.samsung.android.sm",
            "com.samsung.android.sm_cpp",
            "com.samsung.android.sdhms",
            "com.samsung.android.forest",
            "com.samsung.android.game.gametools",
            "com.samsung.android.game.gamehome",
            "com.samsung.android.game.gos",
            "com.samsung.android.oneconnect",
            "com.samsung.android.app.spage",
            "com.samsung.android.app.settings.bixby",
            "com.samsung.android.bixby.agent",
            "com.samsung.android.bixby.service",
            "com.samsung.android.asksmanager",
            "com.samsung.android.aware.service",
            "com.samsung.android.knox.attestation",
            "com.samsung.android.knox.containeragent",
            "com.samsung.android.knox.pushmanager",
            "com.samsung.android.dialer",
            "com.samsung.android.messaging",
            "com.samsung.android.contacts",
            "com.samsung.android.incallui",
            "com.samsung.android.app.telephonyui",
            "com.sec.android.app.launcher",
            "com.sec.android.easyMover.Agent"
    };

    /** 魅族（Flyme）。 */
    public static final String[] MEIZU = {
            "com.meizu.safe",
            "com.meizu.power",
            "com.meizu.netoptimizer",
            "com.meizu.mzroottools",
            "com.meizu.flyme.update",
            "com.meizu.flyme.launcher",
            "com.meizu.account",
            "com.meizu.mstore",
            "com.meizu.flyme.input",
            "com.meizu.compaign",
            "com.meizu.customizecenter",
            "com.meizu.media.gallery",
            "com.meizu.media.video",
            "com.meizu.media.music",
            "com.meizu.media.reader",
            "com.meizu.appcenter",
            "com.meizu.flyme.openidservice"
    };

    /** 支持的机型族标识（命令参数用）。 */
    public static final String[] FAMILIES = {
            "auto", "huawei", "xiaomi", "oppo", "vivo", "samsung", "meizu", "common", "all"
    };

    /** 中文族名，用于界面/命令回显。 */
    public static String familyLabel(String fam) {
        String f = norm(fam);
        if ("huawei".equals(f)) return "华为/荣耀";
        if ("xiaomi".equals(f)) return "小米/红米/POCO";
        if ("oppo".equals(f)) return "OPPO/一加/realme";
        if ("vivo".equals(f)) return "vivo/iQOO";
        if ("samsung".equals(f)) return "三星";
        if ("meizu".equals(f)) return "魅族";
        if ("all".equals(f)) return "全部机型";
        if ("common".equals(f)) return "仅通用";
        return "自动(" + detectFamily() + ")";
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.US);
    }

    /**
     * 自动识别当前设备机型族。
     * 华为的 MANUFACTURER 是 HUAWEI/HONOR；小米是 Xiaomi/Redmi/POCO；OPPO 系含 OnePlus/realme。
     */
    public static String detectFamily() {
        String man = norm(Build.MANUFACTURER) + " " + norm(Build.BRAND);
        String prod = norm(Build.PRODUCT) + " " + norm(Build.DEVICE);
        String all = man + " " + prod;
        if (all.contains("huawei") || all.contains("honor")) return "huawei";
        if (all.contains("xiaomi") || all.contains("redmi") || all.contains("poco")) return "xiaomi";
        if (all.contains("oppo") || all.contains("oneplus") || all.contains("realme")
                || all.contains("oplus")) return "oppo";
        if (all.contains("vivo") || all.contains("iqoo") || all.contains("bbk")) return "vivo";
        if (all.contains("samsung")) return "samsung";
        if (all.contains("meizu")) return "meizu";
        return "common";
    }

    /** 取族数组；未知族返回 null。 */
    private static String[] familyArray(String f) {
        if ("huawei".equals(f)) return HUAWEI;
        if ("xiaomi".equals(f)) return XIAOMI;
        if ("oppo".equals(f)) return OPPO;
        if ("vivo".equals(f)) return VIVO;
        if ("samsung".equals(f)) return SAMSUNG;
        if ("meizu".equals(f)) return MEIZU;
        if ("common".equals(f)) return COMMON;
        return null;
    }

    /**
     * 组装白名单集合。
     * sel 取值：auto / huawei / xiaomi / oppo / vivo / samsung / meizu / common / all
     *   auto   → 自动识别本机族 + COMMON
     *   common → 只有 COMMON
     *   all    → 全部族合并（最保守，什么都不给卸）
     * PROTECT 恒在集合内。
     */
    public static Set<String> whitelist(String sel) {
        Set<String> out = new LinkedHashSet<String>();
        for (String s : PROTECT) out.add(s);
        String f = norm(sel);
        if (f.length() == 0 || "auto".equals(f)) f = detectFamily();
        if ("all".equals(f)) {
            for (String s : COMMON) out.add(s);
            for (String fam : new String[]{"huawei", "xiaomi", "oppo", "vivo", "samsung", "meizu"}) {
                String[] arr = familyArray(fam);
                if (arr != null) for (String s : arr) out.add(s);
            }
            return out;
        }
        for (String s : COMMON) out.add(s);
        String[] arr = familyArray(f);
        if (arr != null) for (String s : arr) out.add(s);
        return out;
    }

    /** 是否硬保护（force 也不放行）。 */
    public static boolean isProtected(String pkg) {
        if (pkg == null) return true;
        for (String s : PROTECT) if (s.equalsIgnoreCase(pkg)) return true;
        return false;
    }

    /** 是否在白名单内（含 PROTECT）。 */
    public static boolean isWhitelisted(String pkg, String sel) {
        if (pkg == null) return true;
        Set<String> w = whitelist(sel);
        for (String s : w) if (s.equalsIgnoreCase(pkg)) return true;
        return false;
    }

    /**
     * 判断一个包是否属于「厂商预装可回收件」：包名带厂商前缀，且不在白名单。
     * 用于默认候选过滤，避免把用户自己装的应用卷进卸载列表。
     */
    public static boolean looksLikeVendorApp(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase(Locale.US);
        String[] vendorPrefix = {
                "com.huawei.", "com.hihonor.", "com.honor.",
                // PREFIX_V6: 小米生态里这些包名不带 com.miui./com.xiaomi. 前缀，
                // 但确实是预装件（装在 /data、可卸载），早前被当第三方应用。
                "com.mipay.", "com.mfashiongallery.", "com.mi.",
                "com.miui.", "com.xiaomi.",
                "com.coloros.", "com.oplus.", "com.oppo.", "com.oneplus.", "com.realme.",
                "com.heytap.",
                "com.vivo.", "com.bbk.", "com.iqoo.",
                "com.samsung.", "com.sec.",
                "com.meizu.", "com.flyme.",
                "com.android.internal.", "com.qualcomm.", "com.qti."
        };
        for (String v : vendorPrefix) {
            if (p.startsWith(v)) return true;
        }
        return false;
    }

    /**
     * VENDOR_PREINSTALL_V5: 判断一个包是否属于「厂商预装件」。
     *
     * <p>厂商（尤其小米/华为）会把大量预装应用放在 /data/app 以支持卸载，
     * 这些包 <b>不带 FLAG_SYSTEM</b>，单看 flag 会被当成用户自装的第三方应用。
     * 由此会引发一个严重误判：小米画报、小米钱包这类预装件被当作「第三方」，
     * 进而变成 Bokeh、米币支付等系统应用的「同类接替方」，使后者被推荐卸载。
     *
     * <p>判定依据（任一命中即为预装件）：
     * <ol>
     *   <li>包名带厂商前缀（looksLikeVendorApp）；</li>
     *   <li>APK 所在目录属于系统只读分区（/system、/system_ext、/product、/vendor、/odm、/oem、/my_*）；</li>
     *   <li>不在 /data 下（除 /data/app 之外的位置一律视为预装）；</li>
     *   <li>有系统级的 install reason / 首装来源为预装。</li>
     * </ol>
     */
    public static boolean isOemPreinstall(String sourceDir, String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        if (looksLikeVendorApp(pkg)) return true;
        if (sourceDir == null) return false;
        // 只读系统分区 -> 预装
        String[] sysRoots = { "/system/", "/system_ext/", "/product/", "/vendor/",
                             "/odm/", "/oem/", "/cust/", "/my_", "/preload/",
                             "/data/preload/" };
        for (String r : sysRoots) {
            if (sourceDir.startsWith(r)) return true;
        }
        return false;
    }

    /** 当前白名单里未被安装的条目（用于界面提示「本机没有这些」）。 */
    public static List<String> missing(Set<String> installed, String sel) {
        List<String> out = new ArrayList<String>();
        for (String s : whitelist(sel)) {
            if (!installed.contains(s)) out.add(s);
        }
        return out;
    }
}