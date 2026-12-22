package com.htserver;

import android.util.Base64;

import java.nio.charset.Charset;

/**
 * 极简 Base64 包装。
 *
 * 为什么要它：把脚本内容写进设备时需要穿过 su -c '...' 与 echo '...' 两层单引号，
 * 中文/换行/引号/反引号都会被 shell 吃掉或截断。统一 base64 后再落地，
 * 内容里只留 [A-Za-z0-9+/=]，彻底规避转义问题。
 */
final class Base64B64 {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private Base64B64() {
    }

    static String encode(String s) {
        if (s == null) return "";
        try {
            return Base64.encodeToString(s.getBytes(UTF8), Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    static String decode(String s) {
        if (s == null || s.length() == 0) return "";
        try {
            byte[] b = Base64.decode(s, Base64.NO_WRAP);
            return new String(b, UTF8);
        } catch (Throwable t) {
            return "";
        }
    }
}