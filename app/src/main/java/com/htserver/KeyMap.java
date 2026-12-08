package com.htserver;

import android.view.KeyEvent;

/**
 * 按键名 -> Android keycode 映射。
 * main.lua 里发送的 ~按键~ 参数，要么是纯数字 keyevent 码（直接透传），
 * 要么是下列字符串名。未识别的名字返回 -1，长按前缀 Long+ 单独标记。
 */
public final class KeyMap {
    /** 特殊：关机（执行 reboot -p，不是 keyevent） */
    public static final int SHUTDOWN = -100;

    private KeyMap() {}

    /** keycode -> 中文名（供无 root 引擎做全局动作映射）。 */
    public static String nameOf(int kc) {
        switch (kc) {
            case 3: return "home";
            case 4: return "返回";
            case 82: return "菜单";
            case 26: return "电源";
            default: return null;
        }
    }

    public static boolean isLong(String name) {
        return name != null && name.startsWith("Long+");
    }

    private static String bare(String name) {
        if (name == null) return "";
        return isLong(name) ? name.substring(5) : name;
    }

    /** 返回 keycode；-1=未知，-100=关机。 */
    public static int resolve(String name) {
        String s = bare(name);
        if (s.length() == 0) return -1;

        // 纯数字 keyevent 码直接透传（客户端绝大多数按键都是这种）
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ignored) {
        }

        if (s.equals("Media Play Pause")) return KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        if (s.equals("Media Rewind")) return KeyEvent.KEYCODE_MEDIA_REWIND;
        if (s.equals("Media Fast Forward")) return KeyEvent.KEYCODE_MEDIA_FAST_FORWARD;
        if (s.equals("Media Previous")) return KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        if (s.equals("Media Next")) return KeyEvent.KEYCODE_MEDIA_NEXT;
        if (s.equals("Dpad Up")) return KeyEvent.KEYCODE_DPAD_UP;
        if (s.equals("Dpad Down")) return KeyEvent.KEYCODE_DPAD_DOWN;
        if (s.equals("Dpad Left")) return KeyEvent.KEYCODE_DPAD_LEFT;
        if (s.equals("Dpad Right")) return KeyEvent.KEYCODE_DPAD_RIGHT;
        if (s.equals("Dpad Center")) return KeyEvent.KEYCODE_DPAD_CENTER;

        if (s.equals("桌面")) return KeyEvent.KEYCODE_HOME;
        if (s.equals("关机")) return SHUTDOWN;
        // 「全屏」在不同厂商电视上映射不同，这里给通用 TV 键；如不匹配改这一行即可
        if (s.equals("全屏")) return KeyEvent.KEYCODE_TV;

        return -1;
    }
}
