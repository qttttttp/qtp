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
    // 播放器广播配置（分类：播放器，默认 MX Player）；空串时用 ExternalIme.DEFAULT_PLAYER_CFG。
    private static final String PLAYER_INTENT_CFG = "player_intent_cfg";
    // 收到剪贴板后，若为网络视频链接是否自动用播放器广播打开（默认开）。
    private static final String CLIP_VIDEO_AUTOPLAY = "clip_video_autoplay";
    private static final String PROJECTION_MODE = "projection_mode"; // 0=会话保活(稳) 1=截完即停(通知闪)
    // 文件上传仓库：上传 apk 后是否立即自动安装（默认开）
    private static final String FILE_AUTO_INSTALL = "file_auto_install";
    // DLNA/UPnP 投屏接收（DMR）：开关、SSDP 监听端口。
    private static final String DLNA_ENABLE = "dlna_enable";
    private static final String DLNA_PORT = "dlna_port";
    private static final String DLNA_UUID = "dlna_uuid";
    private static final String DLNA_NAME = "dlna_name";
    // DLNA/投屏收到连接或播放时，若屏幕是黑的就自动点亮（默认开）
    private static final String DLNA_WAKE_ON_PLAY = "dlna_wake_on_play";
    // 上传 .sh 脚本后是否由服务端执行（默认关，上传时可用 run=1 单次强制执行）
    private static final String FILE_AUTO_RUN_SH = "file_auto_run_sh";
    // 开机自启脚本：目录（相对文件仓库根，如 "scripts"）+ 选中的脚本文件名列表（逗号分隔）
    private static final String BOOT_SH_DIR = "boot_sh_dir";
    private static final String BOOT_SH_LIST = "boot_sh_list";
    private static final String BOOT_SH_ENABLE = "boot_sh_enable";
    // 拔电延时关机：插电时监测，拔电 5 分钟后提示并关机，可取消。
    private static final String CHARGE_SHUTDOWN = "charge_shutdown";
    // ht 桌面背景：文件仓库内图片相对路径（空=无背景）
    private static final String WALLPAPER = "ht_wallpaper";
    // 用户从通知栏手动退出的标志：为 true 时无障碍/BootReceiver 不再自动拉起服务
    private static final String USER_STOPPED = "user_stopped";

    public static String wallpaper(Context c) { return p(c).getString(WALLPAPER, ""); }
    public static void setWallpaper(Context c, String v) { p(c).edit().putString(WALLPAPER, v).commit(); }

    public static boolean userStopped(Context c) { return p(c).getBoolean(USER_STOPPED, false); }
    public static void setUserStopped(Context c, boolean v) { p(c).edit().putBoolean(USER_STOPPED, v).commit(); }

    private Prefs() {}

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static int cmdPort(Context c) { return p(c).getInt(CMD_PORT, 8765); }
    /** 图片端口已并入命令端口（单端口化，v26 起不再单独监听 8888）。 */
    public static int imgPort(Context c) { return cmdPort(c); }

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

    /** 播放器广播配置串；空串表示未配置，播放器调用时回退到 ExternalIme.DEFAULT_PLAYER_CFG。 */
    public static String playerIntentCfg(Context c) {
        return p(c).getString(PLAYER_INTENT_CFG, "");
    }
    public static void setPlayerIntentCfg(Context c, String cfg) {
        p(c).edit().putString(PLAYER_INTENT_CFG, cfg == null ? "" : cfg).commit();
    }

    /** 剪贴板网络视频链接自动用播放器打开：默认开。 */
    public static boolean clipVideoAutoPlay(Context c) {
        return p(c).getBoolean(CLIP_VIDEO_AUTOPLAY, true);
    }
    public static void setClipVideoAutoPlay(Context c, boolean v) {
        p(c).edit().putBoolean(CLIP_VIDEO_AUTOPLAY, v).commit();
    }

    /** 投影模式 0=会话保活（默认，截图稳定）1=截完即停（通知闪现，需每次重建 token） */
    public static int projectionMode(Context c) { return p(c).getInt(PROJECTION_MODE, 0); }
    public static void setProjectionMode(Context c, int v) { p(c).edit().putInt(PROJECTION_MODE, v).commit(); }

    /** 上传 apk 后是否自动安装（默认开）。 */
    public static boolean fileAutoInstall(Context c) { return p(c).getBoolean(FILE_AUTO_INSTALL, true); }
    public static void setFileAutoInstall(Context c, boolean v) { p(c).edit().putBoolean(FILE_AUTO_INSTALL, v).commit(); }

    /** DLNA 投屏接收是否启用（默认开）。 */
    public static boolean dlnaEnabled(Context c) { return p(c).getBoolean(DLNA_ENABLE, true); }
    public static void setDlnaEnabled(Context c, boolean v) { p(c).edit().putBoolean(DLNA_ENABLE, v).commit(); }
    /** DLNA 描述/控制端口，默认 8766；SSDP 固定用组播 239.255.255.250:1900。 */
    public static int dlnaPort(Context c) { return p(c).getInt(DLNA_PORT, 8766); }
    public static void setDlnaPort(Context c, int v) { p(c).edit().putInt(DLNA_PORT, v).commit(); }

    /** DLNA 设备 UDN（首次运行生成并固定，重装才变）。 */
    public static String dlnaUuid(Context c) { return p(c).getString(DLNA_UUID, ""); }
    public static void setDlnaUuid(Context c, String v) { p(c).edit().putString(DLNA_UUID, v == null ? "" : v).commit(); }
    /** DLNA 在投屏列表里显示的名字。 */
    public static String dlnaName(Context c) { return p(c).getString(DLNA_NAME, ""); }
    public static void setDlnaName(Context c, String v) { p(c).edit().putString(DLNA_NAME, v == null ? "" : v).commit(); }
    /** DLNA 收到投屏/播放时自动亮屏（默认开）。 */
    public static boolean dlnaWakeOnPlay(Context c) { return p(c).getBoolean(DLNA_WAKE_ON_PLAY, true); }
    public static void setDlnaWakeOnPlay(Context c, boolean v) { p(c).edit().putBoolean(DLNA_WAKE_ON_PLAY, v).commit(); }
    /** 上传 .sh 后是否由服务端自动执行（默认关）。 */
    public static boolean fileAutoRunSh(Context c) { return p(c).getBoolean(FILE_AUTO_RUN_SH, false); }
    public static void setFileAutoRunSh(Context c, boolean v) { p(c).edit().putBoolean(FILE_AUTO_RUN_SH, v).commit(); }

    /** 开机自启脚本：总开关（默认关）。 */
    public static boolean bootShEnabled(Context c) { return p(c).getBoolean(BOOT_SH_ENABLE, false); }
    public static void setBootShEnabled(Context c, boolean v) { p(c).edit().putBoolean(BOOT_SH_ENABLE, v).commit(); }
    /** 拔电延时关机开关。 */
    public static boolean chargeShutdown(Context c) { return p(c).getBoolean(CHARGE_SHUTDOWN, false); }
    public static void setChargeShutdown(Context c, boolean v) { p(c).edit().putBoolean(CHARGE_SHUTDOWN, v).commit(); }
    /** 开机自启脚本目录（相对文件仓库根；空=仓库根）。 */
    public static String bootShDir(Context c) { return p(c).getString(BOOT_SH_DIR, ""); }
    public static void setBootShDir(Context c, String v) { p(c).edit().putString(BOOT_SH_DIR, v == null ? "" : v).commit(); }
    /** 选中的脚本（相对于 bootShDir 的文件名，逗号分隔；空=全部不选）。 */
    public static String bootShList(Context c) { return p(c).getString(BOOT_SH_LIST, ""); }
    public static void setBootShList(Context c, String v) { p(c).edit().putString(BOOT_SH_LIST, v == null ? "" : v).commit(); }

    //------------------------------------------------------------------
    // 已废弃：MediaProjection 令牌持久化
    //
    // 曾尝试把 resultData（Intent）用 Parcel.marshall() 存起来复用，但必然失败：
    //   RuntimeException: Tried to marshall a Parcel that contained Binder objects.
    // 其 extras 里是 system_server 侧的 IMediaProjection Binder 凭据，
    // Parcel.marshall() 禁止序列化 Binder——这是系统安全限制，无法绕过。
    // 「只点一次」的正解是无障碍截屏（见 HtAccessibility.screenshotPng），
    // 这里仅保留 clearMpToken 用于清理旧版本写入的无效数据。
    //------------------------------------------------------------------
    private static final String MP_TOKEN_B64 = "mp_token_b64";
    private static final String MP_TOKEN_CODE = "mp_token_code";

    public static void clearMpToken(Context c) {
        p(c).edit().remove(MP_TOKEN_CODE).remove(MP_TOKEN_B64).commit();
    }
}
