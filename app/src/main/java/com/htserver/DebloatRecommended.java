package com.htserver;

import android.os.Build;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 机型推荐卸载列表（按机型精确匹配）。
 *
 * <p>与 DebloatWhitelist（黑名单：不动）相反，这里是「肯定可卸」的白名单：
 * 某机型实测过、确认卸载后不影响系统/输入/显示/包管理的预装包清单。
 * 候选列表中命中此表的包，即使第三方同类接替判定不成立，也直接标为【选】。
 *
 * <p>匹配顺序：Build.MODEL → Build.DEVICE → Build.PRODUCT（均转大写去空白）。
 */
public final class DebloatRecommended {

    private DebloatRecommended() {}

    /** 机型 → 推荐卸载包名集合。新增机型只需往这里加一项。 */
    private static final Map<String, String[]> MODELS = new LinkedHashMap<String, String[]>();

    static {
        // 华为 BLA-AL00（Mate 10 Pro / EMUI 9.1）实测可卸清单（51 项）
        MODELS.put("BLA-AL00", new String[]{
                "com.huawei.android.hwouc",
                "com.huawei.android.instantonline",
                "com.huawei.android.instantshare",
                "com.huawei.android.projectmenu",
                "com.huawei.android.thememanager",
                "com.huawei.android.tips",
                "com.huawei.android.totemweather",
                "com.huawei.android.wfdft",
                "com.huawei.aod",
                "com.huawei.appmarket",
                "com.huawei.bd",
                "com.huawei.compass",
                "com.huawei.contacts.sync",
                "com.huawei.contactscamcard",
                "com.huawei.contentsensor",
                "com.huawei.fans",
                "com.huawei.fastapp",
                "com.huawei.hiaction",
                "com.huawei.hicard",
                "com.huawei.hifolder",
                "com.huawei.himovie",
                "com.huawei.hitouch",
                "com.huawei.hwonlineprovisionservice",
                "com.huawei.hwvplayer.youku",
                "com.huawei.imedia.sws",
                "com.huawei.intelligent",
                "com.huawei.languagedownloader",
                "com.huawei.lives",
                "com.huawei.mmitest",
                "com.huawei.mycenter",
                "com.huawei.parentcontrol",
                "com.huawei.pcassistant",
                "com.huawei.phoneservice",
                "com.huawei.printservice",
                "com.huawei.recsys",
                "com.huawei.scanner",
                "com.huawei.screenrecorder",
                "com.huawei.search",
                "com.huawei.skytone",
                "com.huawei.smarthome",
                "com.huawei.suggestion",
                "com.huawei.tips",
                "com.huawei.trustcircle",
                "com.huawei.videoeditor",
                "com.huawei.vrservice",
                "com.huawei.wallet",
                "com.iflytek.speechsuite",
                "com.qeexo.smartshot",
                "com.unionpay.tsmservice",
                "com.vmall.client",
                "com.xy.smartmmsplugin.remote"
        });
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.US);
    }

    /** 当前机型的推荐列表（没有则空集合）。 */
    public static Set<String> forDevice() {
        String[] keys = {Build.MODEL, Build.DEVICE, Build.PRODUCT};
        for (String k : keys) {
            String n = norm(k);
            if (n.length() == 0) continue;
            String[] arr = MODELS.get(n);
            if (arr != null) {
                Set<String> s = new LinkedHashSet<String>();
                for (String a : arr) s.add(a);
                return s;
            }
        }
        // 宽松匹配：MODEL 包含键（如 BLA-AL00-xxx）
        for (String k : keys) {
            String n = norm(k);
            if (n.length() == 0) continue;
            for (Map.Entry<String, String[]> e : MODELS.entrySet()) {
                if (n.contains(e.getKey()) || e.getKey().contains(n)) {
                    Set<String> s = new LinkedHashSet<String>();
                    for (String a : e.getValue()) s.add(a);
                    return s;
                }
            }
        }
        return new LinkedHashSet<String>();
    }

    /** 当前机型是否有推荐列表。 */
    public static boolean hasList() {
        return !forDevice().isEmpty();
    }

    /** 给界面/日志用的机型标签。 */
    public static String deviceTag() {
        return Build.MODEL == null ? "未知机型" : Build.MODEL.trim();
    }
}
