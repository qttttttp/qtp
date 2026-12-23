package com.htserver;

import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;
import android.provider.Settings;

import java.util.List;

/**
 * 通过 MediaSession 控制正在播放的播放器（OK影视 / FongMi 等），无需 root、无需按键注入。
 *
 * 为什么需要「通知使用权」：framework 的
 * {@link MediaSessionManager#getActiveSessions(ComponentName)} 要求调用方是已启用的
 * NotificationListenerService（或持有系统签名级的 MEDIA_CONTENT_CONTROL）。拿到会话之后，
 * play/pause/seekTo/skipToNext 都是标准 TransportControls，任何应用都能调。
 *
 * 对应 OK影视 的按键语义（FongMi 源码）：
 *   左右键 = 快退/快进 10 秒（连按累加，松手才真跳）
 *   OK 键  = 播放/暂停
 *   上/下  = 呼出控制栏（选集、倍速、字幕）；长按上 = 临时 2.0x
 * 这里的 fwd/back 就是「一次 10 秒」，连发多次即等价连按累加。
 */
public final class MediaControl {
    /** OK影视（FongMi 电视版）包名。找不到时退回任意正在播放/暂停的会话。 */
    public static final String PKG_OKYS = "com.fongmi.android.tv";
    /** 快进/快退步长：与 OK影视 遥控器左右键一致（10 秒）。 */
    public static final long SEEK_STEP_MS = 10000L;
    /** FongMi 自定义倍速命令（1 → 1.25 → 1.5 → 2 → 1 循环）。 */
    private static final String ACTION_SPEED = "com.fongmi.android.tv.speed";

    private MediaControl() {}

    /** 是否已获得通知使用权（没有它拿不到 active sessions）。 */
    public static boolean hasListener(Context ctx) {
        try {
            String flat = Settings.Secure.getString(ctx.getContentResolver(),
                    "enabled_notification_listeners");
            return flat != null && flat.contains(ctx.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 找当前可控的播放器会话：优先 OK影视，其次任意有播放状态的会话。 */
    public static MediaController find(Context ctx) {
        // MediaSessionManager 与相关类均为 API 21+。API 19（Android 4.4）上加载会抛
        // NoClassDefFoundError（日志：媒体会话：获取失败 java.lang.NoClassDefFoundError:
        // android.media.session.MediaSessionManager），这里直接短路。
        if (android.os.Build.VERSION.SDK_INT < 21) {
            L.w("媒体会话：系统版本过低（API " + android.os.Build.VERSION.SDK_INT
                    + " < 21），不支持 MediaSession（需 Android 5.0+）");
            return null;
        }
        try {
            MediaSessionManager msm = (MediaSessionManager)
                    ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            ComponentName listener = new ComponentName(ctx, HtNotificationListener.class);
            List<MediaController> list = msm.getActiveSessions(listener);
            MediaController any = null;
            for (MediaController mc : list) {
                if (mc == null || mc.getPlaybackState() == null) continue;
                if (PKG_OKYS.equals(mc.getPackageName())) return mc;
                if (any == null) any = mc;
            }
            return any;
        } catch (SecurityException e) {
            L.w("媒体会话：没有通知使用权，无法读取会话列表");
            return null;
        } catch (Throwable t) {
            L.w("媒体会话：获取失败 " + t);
            return null;
        }
    }

    /** 当前会话的简要状态，给客户端回显用。 */
    public static String status(Context ctx) {
        MediaController mc = find(ctx);
        if (mc == null) {
            return hasListener(ctx)
                    ? "ERR: 当前没有可控的媒体会话（请先在电视上打开 OK影视 并开始播放）"
                    : "ERR: 未开启「通知使用权」——电视设置 → 应用 → 特殊权限 → 通知使用权 → 打开 ht服务端";
        }
        PlaybackState st = mc.getPlaybackState();
        String state = st == null ? "unknown" : stateName(st.getState());
        long pos = st == null ? 0 : Math.max(0, st.getPosition());
        long dur = durationOf(mc);
        float speed = st == null ? 1f : st.getPlaybackSpeed();
        return "OK " + mc.getPackageName() + " " + state
                + " " + (pos / 1000) + "/" + (dur > 0 ? (dur / 1000) : -1) + "s"
                + " " + speed + "x";
    }

    /** framework PlaybackState 没有时长，时长在 MediaMetadata 里。 */
    private static long durationOf(MediaController mc) {
        try {
            MediaMetadata md = mc.getMetadata();
            if (md == null) return 0;
            return md.getLong(MediaMetadata.METADATA_KEY_DURATION);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String stateName(int s) {
        switch (s) {
            case PlaybackState.STATE_PLAYING: return "playing";
            case PlaybackState.STATE_PAUSED: return "paused";
            case PlaybackState.STATE_STOPPED: return "stopped";
            case PlaybackState.STATE_BUFFERING: return "buffering";
            case PlaybackState.STATE_NONE: return "none";
            default: return "state" + s;
        }
    }

    /** 媒体键（KEYCODE_MEDIA_*）→ 会话动作；返回 null 表示无法用会话处理。 */
    public static String handleKey(Context ctx, int keycode) {
        MediaController mc = find(ctx);
        if (mc == null) return null;
        PlaybackState st = mc.getPlaybackState();
        MediaController.TransportControls tc = mc.getTransportControls();
        try {
            switch (keycode) {
                case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    if (st != null && st.getState() == PlaybackState.STATE_PLAYING) {
                        tc.pause();
                        return "OK(播放/暂停·媒体会话→暂停)";
                    }
                    tc.play();
                    return "OK(播放/暂停·媒体会话→播放)";
                case android.view.KeyEvent.KEYCODE_MEDIA_PLAY:
                    tc.play();
                    return "OK(播放·媒体会话)";
                case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE:
                    tc.pause();
                    return "OK(暂停·媒体会话)";
                case android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    return seek(mc, SEEK_STEP_MS);
                case android.view.KeyEvent.KEYCODE_MEDIA_REWIND:
                    return seek(mc, -SEEK_STEP_MS);
                case android.view.KeyEvent.KEYCODE_MEDIA_NEXT:
                    tc.skipToNext();
                    return "OK(下一个·媒体会话)";
                case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    tc.skipToPrevious();
                    return "OK(上一个·媒体会话)";
                default:
                    return null;
            }
        } catch (Throwable t) {
            L.w("媒体会话按键失败(" + keycode + "): " + t);
            return null;
        }
    }

    public static String seek(MediaController mc, long deltaMs) {
        try {
            PlaybackState st = mc.getPlaybackState();
            if (st == null) return "ERR: 播放器暂无播放状态";
            if ((st.getActions() & PlaybackState.ACTION_SEEK_TO) == 0) {
                return "ERR: 当前播放器不支持定位（直播流无法快进/快退）";
            }
            long dur = durationOf(mc);
            long target = st.getPosition() + deltaMs;
            if (target < 0) target = 0;
            if (dur > 0 && target > dur) target = dur;
            mc.getTransportControls().seekTo(target);
            return "OK(" + (deltaMs > 0 ? "快进 " : "快退 ")
                    + Math.abs(deltaMs) / 1000 + "s → " + (target / 1000) + "s)";
        } catch (Throwable t) {
            return "ERR: 定位失败 " + t;
        }
    }

    /**
     * 倍速：走 FongMi 的自定义会话命令（1→1.25→1.5→2→1）。
     *
     * 动作名不是写死的常量，而是「会话包名 + .speed」——FongMi 源码里是
     * {@code BuildConfig.APPLICATION_ID + ".speed"}，OK影视 等二改版的包名与官方不同，
     * 写死 com.fongmi.android.tv.speed 在二改版上会被忽略。
     * 发完读回 playbackSpeed 确认：没变化说明该播放器不支持这条命令。
     */
    public static String speed(Context ctx) {
        MediaController mc = find(ctx);
        if (mc == null) return "ERR: 当前没有可控的媒体会话";
        PlaybackState st0 = mc.getPlaybackState();
        float before = st0 == null ? 1f : st0.getPlaybackSpeed();
        String pkg = mc.getPackageName();
        String action = (pkg == null || pkg.length() == 0) ? ACTION_SPEED : pkg + ".speed";
        try {
            mc.getTransportControls().sendCustomAction(action, null);
        } catch (Throwable t) {
            return "ERR: 倍速切换失败 " + t;
        }
        try { Thread.sleep(250); } catch (InterruptedException ignored) { }
        PlaybackState st1 = mc.getPlaybackState();
        float after = st1 == null ? before : st1.getPlaybackSpeed();
        if (after != before) return "OK(倍速 " + after + "x)";
        return "ERR: 播放器没有响应倍速命令（" + pkg + " 不支持 " + action + "），"
                + "请在控制栏里手动选倍速；长按「上」可临时 2 倍";
    }

    /** 音量走 AudioManager，不需要任何权限，也不依赖会话。 */
    public static String volume(Context ctx, boolean up) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return "ERR: 无音频服务";
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI);
            return "OK(音量" + (up ? "+" : "-") + " " + am.getStreamVolume(AudioManager.STREAM_MUSIC) + ")";
        } catch (Throwable t) {
            return "ERR: 音量调整失败 " + t;
        }
    }

    /** 统一命令入口：~媒体~<动作> */
    public static String command(Context ctx, String action) {
        String a = action == null ? "" : action.trim().toLowerCase();
        try {
            if (a.equals("status") || a.length() == 0) return status(ctx);
            if (a.equals("play")) {
                MediaController mc = find(ctx);
                if (mc == null) return status(ctx);
                mc.getTransportControls().play();
                return "OK(播放)";
            }
            if (a.equals("pause")) {
                MediaController mc = find(ctx);
                if (mc == null) return status(ctx);
                mc.getTransportControls().pause();
                return "OK(暂停)";
            }
            if (a.equals("toggle")) {
                MediaController mc = find(ctx);
                if (mc == null) return status(ctx);
                PlaybackState st = mc.getPlaybackState();
                if (st != null && st.getState() == PlaybackState.STATE_PLAYING) {
                    mc.getTransportControls().pause();
                    return "OK(暂停)";
                }
                mc.getTransportControls().play();
                return "OK(播放)";
            }
            if (a.equals("next")) {
                MediaController mc = find(ctx);
                if (mc == null) return status(ctx);
                mc.getTransportControls().skipToNext();
                return "OK(下一个)";
            }
            if (a.equals("prev")) {
                MediaController mc = find(ctx);
                if (mc == null) return status(ctx);
                mc.getTransportControls().skipToPrevious();
                return "OK(上一个)";
            }
            if (a.equals("speed")) return speed(ctx);
            if (a.startsWith("fwd") || a.startsWith("back")) {
                MediaController mc = find(ctx);
                if (mc == null) return status(ctx);
                long step = SEEK_STEP_MS;
                String num = a.replace("fwd", "").replace("back", "").replace("s", "").trim();
                if (num.length() > 0) {
                    try { step = Math.abs(Long.parseLong(num)) * 1000L; } catch (Exception ignored) {}
                }
                return seek(mc, a.startsWith("fwd") ? step : -step);
            }
            if (a.equals("volup") || a.equals("vol+")) return volume(ctx, true);
            if (a.equals("voldown") || a.equals("vol-")) return volume(ctx, false);
            return "ERR: 未知媒体动作 " + action
                    + "（可用 play/pause/toggle/next/prev/fwd/back/speed/vol+/vol-/status）";
        } catch (Throwable t) {
            return "ERR: 媒体控制失败 " + t;
        }
    }
}
