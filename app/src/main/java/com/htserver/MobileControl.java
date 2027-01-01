package com.htserver;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * v97: 禁用 / 恢复「移动网络与 SIM 相关功能」，WiFi 保持不动。
 * 做法：
 *   1) 关移动数据：svc data disable + settings global mobile_data=0 / data_roaming=0
 *   2) 停用 telephony / SIM 相关系统包：pm disable-user --user 0 <pkg>
 *      （com.android.phone、providers.telephony、stk、mms、smspush 等）
 *   3) 记录被停用的包，恢复时逐个 pm enable 并重新打开移动数据。
 * 依赖 Shell.exec（root 或本地 ADB 引擎的 shell 身份）。
 */
public final class MobileControl {
    private static final String SP = "htcell";
    private static final String K_OFF = "off";
    private static final String K_DISABLED = "disabled_pkgs";

    /** 移动网络/SIM 相关包（存在才停用）。 */
    private static final String[] CORE = {
            "com.android.phone",
            "com.android.providers.telephony",
            "com.android.stk",
            "com.android.stk2",
            "com.android.mms",
            "com.android.smspush"
    };

    private MobileControl() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static boolean isOff(Context c) {
        return sp(c).getBoolean(K_OFF, false);
    }

    private static String sh(String cmd) {
        try {
            String r = Shell.exec(cmd, 6000);
            return r == null ? "" : r;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 禁用移动网络 + SIM 相关功能（保留 WiFi）。 */
    public static String disable(Context c) {
        StringBuilder sb = new StringBuilder();
        sh("svc data disable");
        sh("settings put global mobile_data 0");
        sh("settings put global mobile_data0 0");
        sh("settings put global data_roaming 0");
        sh("settings put global data_roaming0 0");
        StringBuilder done = new StringBuilder();
        for (int i = 0; i < CORE.length; i++) {
            String p = CORE[i];
            String r = sh("pm disable-user --user 0 " + p);
            if (r.contains("new state: disabled-user") || r.contains("Success")) {
                if (done.length() > 0) done.append(',');
                done.append(p);
                sb.append(p).append("已停用;");
            }
        }
        sp(c).edit().putBoolean(K_OFF, true).putString(K_DISABLED, done.toString()).commit();
        sb.append("移动数据已关; WiFi 保持");
        L.i("禁用移动网络/SIM: " + sb);
        return "OK(" + sb + ")";
    }

    /** 恢复移动网络与 SIM 相关功能。 */
    public static String restore(Context c) {
        StringBuilder sb = new StringBuilder();
        sh("svc data enable");
        sh("settings put global mobile_data 1");
        sh("settings put global data_roaming 1");
        String list = sp(c).getString(K_DISABLED, "");
        if (list != null && list.length() > 0) {
            String[] ps = list.split(",");
            for (int i = 0; i < ps.length; i++) {
                String p = ps[i].trim();
                if (p.length() == 0) continue;
                sh("pm enable " + p);
                sb.append(p).append("已启用;");
            }
        }
        sp(c).edit().putBoolean(K_OFF, false).putString(K_DISABLED, "").commit();
        sb.append("移动数据已开");
        L.i("恢复移动网络/SIM: " + sb);
        return "OK(" + sb + ")";
    }

    public static String status(Context c) {
        return "移动网络/SIM=" + (isOff(c) ? "已禁用" : "正常");
    }
}
