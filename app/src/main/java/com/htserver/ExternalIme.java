package com.htserver;

import android.content.Context;
import android.content.Intent;

/**
 * 第三方输入法广播上屏通道（Tasker 式，无需 root）。
 * 例：同文/Trime 输入法提供 com.osfans.trime.Commit_tasker 广播接收器，
 * extra "text" = "a" + 要上屏的文字（%yan1 是 Tasker 变量占位符，实际替换为文字）。
 *
 * 通道可在界面切换：0=仅内置输入法 1=第三方广播(Trime) 2=两者都发。
 * 广播 action / extra key / 前缀都可通过 Prefs 配置，默认 Trime 协议。
 */
public final class ExternalIme {
    public static final String DEFAULT_ACTION = "com.osfans.trime.Commit_tasker";
    public static final String DEFAULT_EXTRA = "text";
    public static final String DEFAULT_PREFIX = "a";

    private ExternalIme() {}

    /** 发送文字给第三方输入法上屏。返回是否成功发出广播。 */
    public static boolean commit(Context ctx, String text) {
        if (text == null || text.length() == 0) return false;
        try {
            String action = Prefs.extImeAction(ctx);
            String extra = Prefs.extImeExtra(ctx);
            String prefix = Prefs.extImePrefix(ctx);
            String value = (prefix == null ? "" : prefix) + text;
            Intent i = new Intent(action);
            i.putExtra(extra, value);
            ctx.sendBroadcast(i);
            L.i("第三方输入法广播: " + action + " " + extra + "=" + value);
            return true;
        } catch (Throwable t) {
            L.e("第三方输入法广播失败: " + t);
            return false;
        }
    }
}
