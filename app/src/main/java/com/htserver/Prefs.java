package com.htserver;

import android.content.Context;
import android.content.SharedPreferences;

/** 配置持久化：端口 / 引擎模式 / 音量流。 */
public final class Prefs {
    private static final String NAME = "htserver";
    private static final String CMD_PORT = "cmd_port";
    private static final String IMG_PORT = "img_port";
    private static final String MODE = "engine_mode";       // 0=自动 1=root 2=无障碍
    private static final String STREAM = "audio_stream";    // AudioManager.STREAM_*
    // 输入通道：0=仅内置输入法 1=第三方广播(Trime) 2=两者都发
    private static final String INPUT_CHANNEL = "input_channel";
    private static final String EXT_IME_ACTION = "ext_ime_action";
    private static final String EXT_IME_EXTRA = "ext_ime_extra";
    private static final String EXT_IME_PREFIX = "ext_ime_prefix";
    // 完整第三方 Intent 配置（序列化串，见 ExternalIme.parseConfig）；非空时优先于上面三项。
    private static final String EXT_INTENT_CFG = "ext_intent_cfg";
    private static final String PROJECTION_MODE = "projection_mode"; // 0=会话保活(稳) 1=截完即停(通知闪)

    private Prefs() {}

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static int cmdPort(Context c) { return p(c).getInt(CMD_PORT, 8765); }
    public static int imgPort(Context c) { return p(c).getInt(IMG_PORT, 8888); }

    /** 0=自动（优先 root，无 root 用无障碍）1=强制 root 2=强制无障碍 */
    public static int mode(Context c) { return p(c).getInt(MODE, 0); }
    public static void setMode(Context c, int m) { p(c).edit().putInt(MODE, m).commit(); }

    /** 音量流：默认媒体音量 3 (STREAM_MUSIC) */
    public static int stream(Context c) { return p(c).getInt(STREAM, 3); }
    public static void setStream(Context c, int s) { p(c).edit().putInt(STREAM, s).commit(); }

    public static void setPorts(Context c, int cmd, int img) {
        p(c).edit().putInt(CMD_PORT, cmd).putInt(IMG_PORT, img).commit();
    }

    /** 输入通道 0=内置 1=第三方广播 2=两者都发 */
    public static int inputChannel(Context c) { return p(c).getInt(INPUT_CHANNEL, 0); }
    public static void setInputChannel(Context c, int v) { p(c).edit().putInt(INPUT_CHANNEL, v).commit(); }

    public static String extImeAction(Context c) {
        return p(c).getString(EXT_IME_ACTION, ExternalIme.DEFAULT_ACTION);
    }
    public static String extImeExtra(Context c) {
        return p(c).getString(EXT_IME_EXTRA, ExternalIme.DEFAULT_EXTRA);
    }
    public static String extImePrefix(Context c) {
        return p(c).getString(EXT_IME_PREFIX, ExternalIme.DEFAULT_PREFIX);
    }
    public static void setExtIme(Context c, String action, String extra, String prefix) {
        p(c).edit().putString(EXT_IME_ACTION, action)
              .putString(EXT_IME_EXTRA, extra)
              .putString(EXT_IME_PREFIX, prefix).commit();
    }

    /** 完整 Intent 配置串（ExternalIme 序列化格式）；空串表示未配置，回退到旧三项。 */
    public static String extIntentCfg(Context c) {
        return p(c).getString(EXT_INTENT_CFG, "");
    }
    public static void setExtIntentCfg(Context c, String cfg) {
        p(c).edit().putString(EXT_INTENT_CFG, cfg == null ? "" : cfg).commit();
    }

    /** 投影模式 0=会话保活（默认，截图稳定）1=截完即停（通知闪现，需每次重建 token） */
    public static int projectionMode(Context c) { return p(c).getInt(PROJECTION_MODE, 0); }
    public static void setProjectionMode(Context c, int v) { p(c).edit().putInt(PROJECTION_MODE, v).commit(); }

    //------------------------------------------------------------------
    // 截屏授权令牌持久化（Tasker 同款做法：授权一次，重启后复用）
    // resultData 里装的是 system_server 侧的 binder 凭据，序列化成 Base64 存起来，
    // 新进程反序列化后仍指向同一个系统对象，因此不需要重新弹授权框。
    // Android 14+ 对同一 Intent 复用有限制（会抛 SecurityException），
    // 届时自动清除并回退到「重新授权 / 无障碍截屏」。
    //------------------------------------------------------------------
    private static final String MP_TOKEN_B64 = "mp_token_b64";
    private static final String MP_TOKEN_CODE = "mp_token_code";

    public static void setMpToken(Context c, int code, String b64) {
        p(c).edit().putInt(MP_TOKEN_CODE, code).putString(MP_TOKEN_B64, b64).commit();
    }

    public static int mpTokenCode(Context c) { return p(c).getInt(MP_TOKEN_CODE, 0); }

    public static String mpToken(Context c) { return p(c).getString(MP_TOKEN_B64, null); }

    public static void clearMpToken(Context c) {
        p(c).edit().remove(MP_TOKEN_CODE).remove(MP_TOKEN_B64).commit();
    }
}
