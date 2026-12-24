package com.htserver;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.SearchManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.KeyEvent;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 无 root 执行引擎（面向安卓高版本）。
 * 利用系统公开 API + 无障碍服务，覆盖绝大多数遥控命令：
 *   - 点击 / 滑动 / 长按 / 文字输入：无障碍 dispatchGesture + ACTION_SET_TEXT
 *   - 媒体键：AudioManager.dispatchMediaKeyEvent
 *   - 音量 / 静音：AudioManager
 *   - HOME / 返回 / 最近任务 / 通知 / 电源菜单 / 锁屏：performGlobalAction
 *   - 应用列表 / 打开：PackageManager + startActivity
 *   - 截图：MediaProjection（见 CaptureManager）
 * 系统级硬按键（电源键/数字键/Dpad 等真正的 keyevent 注入）在 Android 上
 * 受 INJECT_EVENTS 签名权限保护，无 root 无法直接注入，会给出明确提示与替代方案。
 */
public final class NoRootExecutor {
    private final Context ctx;
    private final AudioManager am;

    public NoRootExecutor(Context ctx) {
        this.ctx = ctx;
        this.am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
    }

    //==================================================================
    // 按键：尽力用公开 API 映射，做不到则明确提示
    //==================================================================
    public String key(int kc, boolean longPress) {
        // 数字键 0~9：Tasker / ADBKeyboard 式——把数字作为文本「输入」进去，
        // 而不是注入硬件 keyevent。客户端逐位发（十位+个位），用追加保证多位台号正确。
        // 发送不等同于上屏：即使当前无输入框焦点，命令仍视为已发出（广播成功即 OK），
        // 不再因"找不到输入框"报 ERR——这正是「没输入框也能发送」的语义。
        if (kc >= KeyEvent.KEYCODE_0 && kc <= KeyEvent.KEYCODE_9) {
            String digit = String.valueOf((char) ('0' + (kc - KeyEvent.KEYCODE_0)));
            return sendByChannel(digit, true);
        }
        // 媒体键：先走 MediaSession（OK影视/FongMi 的播放会话，无需 root），
        // 拿不到会话再退回 AudioManager.dispatchMediaKeyEvent（多数机型上受签名权限限制）。
        int media = mediaKeycode(kc);
        if (media > 0) {
            String viaSession = MediaControl.handleKey(ctx, media);
            if (viaSession != null) return viaSession;
            return dispatchMedia(media);
        }
        // 音量 / 静音
        if (kc == 24) return volume(AudioManager.ADJUST_RAISE, "音量+");
        if (kc == 25) return volume(AudioManager.ADJUST_LOWER, "音量-");
        if (kc == 164) return mute();

        // 全局动作
        String s = KeyMap.nameOf(kc);
        if (s != null) {
            if (s.equals("桌面") || s.equals("home")) {
                return global(2, "桌面"); // GLOBAL_ACTION_HOME
            }
            if (s.equals("关机")) {
                return powerMenu();
            }
        }
        if (kc == 4) return global(1, "返回");       // BACK
        if (kc == 187 || kc == 82) return global(3, "菜单/最近任务"); // RECENTS

        // 全屏：无 root 无法实现系统级 KEYCODE_TV 注入，改用无障碍的重放手段：
        //   ① 按文案点播放器内的「全屏/退出全屏」按钮；② 双击画面中心（多数播放器双击切换全屏）。
        if (kc == KeyEvent.KEYCODE_TV || (s != null && s.equals("全屏"))) {
            HtAccessibility a = HtAccessibility.get();
            if (a == null) return "ERR: 全屏需要无障碍服务；请在电视端 ht服务端 →「权限/自启动」开启无障碍";
            String hit = a.clickByText("全屏", "退出全屏", "全屏播放", "全屏幕", "fullscreen", "Full screen");
            if (hit != null) return "OK(全屏·点击" + hit + "按钮)";
            if (a.doubleTapCenter()) return "OK(全屏·双击画面)";
            return "ERR: 没找到全屏按钮、双击也未生效（当前应用可能不支持）。可先用「取点」手动点全屏图标，或改用 root 模式";
        }

        // 搜索：KEYCODE_SEARCH 是系统级按键，无 root 无法注入。退而求其次：
        //   ① 按文案点界面上的「搜索」图标（多数视频 App 首页有放大镜按钮）；
        //   ② 发 android.intent.action.SEARCH / WEB_SEARCH 广播拉起搜索界面（设备相关）。
        if (kc == KeyEvent.KEYCODE_SEARCH) {
            HtAccessibility a = HtAccessibility.get();
            if (a != null) {
                String hit = a.clickByText("搜索", "搜索视频", "Search", "search");
                if (hit != null) return "OK(搜索·点击" + hit + "按钮)";
            }
            try {
                Intent it = new Intent(Intent.ACTION_SEARCH);
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (android.os.Build.VERSION.SDK_INT >= 16) {
                    it.putExtra(SearchManager.QUERY, "");
                }
                ctx.startActivity(it);
                return "OK(搜索·已拉起系统搜索界面)";
            } catch (Throwable t) {
                L.w("搜索界面拉起失败: " + t);
            }
            return "ERR: 搜索键是无 root 无法注入的系统键；已尝试点搜索图标/拉起搜索界面均未成功。"
                    + "可开启无障碍点界面搜索按钮，或用 root 模式发真实搜索键";
        }

        // 方向键 / 确定：无 root 注入不了 keyevent，改用无障碍「焦点移动 → 滚动 → 滑动」三级替代
        if (kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN
                || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
            return dpad(kc, longPress);
        }
        if (kc == KeyEvent.KEYCODE_DPAD_CENTER) {
            HtAccessibility h = HtAccessibility.get();
            if (h == null) return "ERR: 确定键需要无障碍服务（root 模式可直接发 keyevent）";
            return h.clickFocused() ? "OK(确定·点击焦点)" : "ERR: 当前界面没有可点击的焦点项";
        }

        // 其余系统级硬按键（电源/数字等）注入受限
        return "ERR: 按键码 " + kc + " 属于系统级按键，无 root 无法注入；"
                + "请用「取点」视图点击屏幕对应位置代替";
    }

    /**
     * 方向键的无障碍实现（无 root 环境）。
     *
     * 为什么要三级降级：
     *  1) 焦点移动：绝大多数原生 View / RecyclerView 类 TV 界面，ACTION_FOCUS 就是 requestFocus，
     *     效果与物理遥控器完全一致，优先用它；
     *  2) 滚动：焦点项不可聚焦或界面是自绘时，对可滚动容器发 ACTION_SCROLL_*，列表能翻页；
     *  3) 滑动：最后才用触摸手势兜底（TV 界面多半不响应，但部分投屏类应用可以）。
     */
    private String dpad(int kc, boolean longPress) {
        HtAccessibility a = HtAccessibility.get();
        String name = kc == KeyEvent.KEYCODE_DPAD_UP ? "上"
                : kc == KeyEvent.KEYCODE_DPAD_DOWN ? "下"
                : kc == KeyEvent.KEYCODE_DPAD_LEFT ? "左" : "右";
        if (a == null) {
            return "ERR: 方向键需要无障碍服务（root 模式可直接发 keyevent）";
        }
        int dx = kc == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : kc == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        int dy = kc == KeyEvent.KEYCODE_DPAD_UP ? -1 : kc == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;

        // 长按方向键：连走 3 格（无 root 没有系统级 repeat，只能自己补）
        int times = longPress ? 3 : 1;
        boolean moved = false;
        for (int i = 0; i < times; i++) {
            if (!a.focusMove(dx, dy)) break;
            moved = true;
        }
        if (moved) return "OK(方向" + name + (longPress ? "×3" : "") + "·焦点)";

        int dir = kc == KeyEvent.KEYCODE_DPAD_UP ? 0 : kc == KeyEvent.KEYCODE_DPAD_DOWN ? 1
                : kc == KeyEvent.KEYCODE_DPAD_LEFT ? 2 : 3;
        if (a.scrollDir(dir)) return "OK(方向" + name + "·滚动)";
        if (a.swipeGesture(dir)) return "OK(方向" + name + "·滑动)";
        return "ERR: 方向" + name + "没找到可移动的焦点，也没有可滚动区域；可用「取点」直接点";
    }

    private int mediaKeycode(int kc) {
        switch (kc) {
            case 85: return KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            case 89: return KeyEvent.KEYCODE_MEDIA_REWIND;
            case 90: return KeyEvent.KEYCODE_MEDIA_FAST_FORWARD;
            case 88: return KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            case 87: return KeyEvent.KEYCODE_MEDIA_NEXT;
            default: return -1;
        }
    }

    /**
     * 亮屏（黑屏/待机后把屏幕叫醒）。
     *
     * 安卓9(API28)起系统收紧后台唤醒：普通进程的 WakeLock(ACQUIRE_CAUSES_WAKEUP)
     * 已基本点不亮屏幕，后台 startActivity 也会被「后台启动限制」拦截，所以旧版
     * 在安卓9上「似乎无效」。Tasker/闹钟/来电能亮屏，靠的是系统允许的高优先级
     * 「全屏 Intent 通知」打断。据此重写为四层，逐级兜底并记录每一步日志：
     *  1) 屏幕本来就亮 → 直接返回；
     *  2) 有 root → 直接执行 input keyevent 224(KEYCODE_WAKEUP)，最可靠；
     *  3) 发「来电式全屏通知」(fullScreenIntent) → 系统据此点亮屏幕并拉起 WakeActivity；
     *  4) 兜底：WakeLock + 直接启动透明 WakeActivity（低版本/未Restricted 的设备）。
     */
    public String wakeScreen() {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        boolean interactive = false;
        // isInteractive() 是 API 20+；API 19（Android 4.4）上直接调会抛
        // NoSuchMethodError，被 catch 吃掉后 interactive 恒为 false，
        // 于是「屏幕明明亮着」也走完整套亮屏，且启动的透明
        // WakeActivity 会把刚拉起的 MX Player 顶到后台 →「投屏后没有前台播放」。
        try {
            if (pm != null) {
                if (android.os.Build.VERSION.SDK_INT >= 20) interactive = pm.isInteractive();
                else interactive = pm.isScreenOn();
            }
        } catch (Throwable ignored) {}
        if (interactive) return "OK(屏幕已亮)";

        StringBuilder trace = new StringBuilder("亮屏(屏幕灭): ");

        // 2) 有 root → KEYCODE_WAKEUP=224，只唤醒不切换（用 26 电源键可能把已灭屏又按灭/切换）
        try {
            if (Shell.hasRoot()) {
                String r = Shell.exec("input keyevent 224", 3000);
                trace.append("root键=").append(shortOf(r)).append("; ");
                L.i("亮屏：root input keyevent 224 -> " + r);
            } else {
                trace.append("无root; ");
            }
        } catch (Throwable t) {
            trace.append("root键失败; ");
            L.w("亮屏：root 唤醒失败 " + t);
        }

        // 3) 来电式全屏通知：安卓9+ 无 root 的关键手段（闹钟/来电同款）
        try {
            wakeByFullScreenNotification();
            trace.append("全屏通知=已发; ");
            L.i("亮屏：已发送全屏 Intent 通知（来电式）");
        } catch (Throwable t) {
            trace.append("全屏通知失败; ");
            L.w("亮屏：全屏通知失败 " + t);
        }

        // 4) 兜底：唤醒锁 + 直接启动透明 Activity（兼容低版本 / 未限制后台的设备）
        try {
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                                | PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.ON_AFTER_RELEASE, "htserver:wake");
                wl.setReferenceCounted(false);
                wl.acquire(4000);
                trace.append("唤醒锁=已申请; ");
                L.i("亮屏：已申请唤醒锁(ACQUIRE_CAUSES_WAKEUP)");
            }
        } catch (Throwable t) {
            L.w("亮屏：唤醒锁失败 " + t);
        }
        try {
            Intent i = new Intent(ctx, WakeActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            ctx.startActivity(i);
            trace.append("Activity=已启动");
            L.i("亮屏：已启动透明 WakeActivity");
        } catch (Throwable t) {
            trace.append("Activity=被拦截");
            L.w("亮屏：启动亮屏页失败（后台启动限制） " + t);
        }
        return "OK(" + trace + ")";
    }

    private static String shortOf(String s) {
        if (s == null || s.trim().isEmpty()) return "空";
        String t = s.trim().replace('\n', ' ');
        return t.length() > 24 ? t.substring(0, 24) : t;
    }

    /**
     * 「来电式全屏通知」点亮屏幕。
     * 安卓9+ 普通应用后台无法直接亮屏/启动 Activity，但高优先级通知携带的
     * fullScreenIntent 属于系统允许的打断（闹钟、来电即此原理）：系统收到后会
     * 点亮屏幕并直接把 WakeActivity 拉到前台，不受后台启动限制。
     * 通知渠道用 IMPORTANCE_HIGH，1.2 秒后自动撤掉，不会常驻通知栏。
     */
    private void wakeByFullScreenNotification() {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        final int nid = 0x4857414b; // "HWAK"
        final String chId = "htwake";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(chId, "亮屏唤醒",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("来电式全屏通知，用于点亮电视屏幕");
            nm.createNotificationChannel(ch);
        }
        Intent it = new Intent(ctx, WakeActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) fl |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(ctx, nid, it, fl);

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(ctx, chId) : new Notification.Builder(ctx);
        int icon = ctx.getApplicationInfo().icon;
        if (icon == 0) icon = android.R.drawable.ic_lock_idle_alarm;
        b.setSmallIcon(icon)
         .setContentTitle("ht 亮屏")
         .setContentText("正在点亮屏幕")
         .setPriority(Notification.PRIORITY_MAX)
         .setOngoing(false)
         .setAutoCancel(true);
        // setCategory 是 API 21+，API 19 直接调会抛 NoSuchMethodError（日志：
        // 亮屏：全屏通知失败 java.lang.NoSuchMethodError: Notification$Builder.setCategory）。
        if (Build.VERSION.SDK_INT >= 21) {
            b.setCategory(Notification.CATEGORY_CALL);
        }
        if (android.os.Build.VERSION.SDK_INT >= 9) {
            b.setFullScreenIntent(pi, true);
        } else {
            b.setContentIntent(pi);
        }
        nm.notify(nid, b.build());
        // 1.2 秒后撤掉通知，避免常驻通知栏
        try {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                public void run() {
                    try { nm.cancel(nid); } catch (Throwable ignored) {}
                }
            }, 1200);
        } catch (Throwable ignored) {}
    }

    private String dispatchMedia(int keycode) {
        try {
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keycode));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keycode));
            return "OK(媒体键" + keycode + ")";
        } catch (SecurityException se) {
            return "ERR: 媒体键被系统拒绝（缺通知使用权）。请在电视上打开 ht服务端 →「权限/自启动」→ 通知使用权，"
                    + "之后快进/暂停会走播放器会话直接控制";
        } catch (Throwable t) {
            return "ERR: 媒体键发送失败 " + t;
        }
    }

    private String volume(int dir, String label) {
        try {
            am.adjustVolume(dir, 0);
            return "OK(" + label + ")";
        } catch (Throwable t) {
            return "ERR: 音量调整失败 " + t;
        }
    }

    private String mute() {
        try {
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC,
                    cur == 0 ? am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2 : 0, 0);
            return "OK(静音切换)";
        } catch (Throwable t) {
            return "ERR: 静音失败 " + t;
        }
    }

    /**
     * 亮度：OK影视 / FongMi 全屏播放时，屏幕**左侧**上下滑就是调亮度
     * （右侧上下滑是音量、水平滑是进度）。App 没有亮度按键、会话里也没有亮度命令，
     * 唯一通道就是把这个手势用系统手势注入重放一遍。
     */
    public String brightness(int dir) {
        HtAccessibility a = HtAccessibility.get();
        if (a == null) return "ERR: 需要开启无障碍服务才能模拟亮度手势（播放器只认左侧上下滑）";
        if (!a.brightnessSwipe(dir)) return "ERR: 亮度手势注入失败（需安卓 7.0+ 且无障碍可用）";
        return dir > 0 ? "OK(亮度+ 左侧上滑)" : "OK(亮度- 左侧下滑)";
    }

    private String global(int action, String label) {
        HtAccessibility a = HtAccessibility.get();
        if (a == null) return "ERR: 无障碍服务未开启，无法执行「" + label + "」";
        return a.globalAction(action) ? ("OK(" + label + ")") : "ERR: 「" + label + "」执行失败";
    }

    private String powerMenu() {
        HtAccessibility a = HtAccessibility.get();
        if (a == null) return "ERR: 关机需要 root 或开启无障碍服务";
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            return a.globalAction(6) ? "OK(电源菜单)" : "ERR: 电源菜单执行失败"; // POWER_DIALOG
        }
        return "ERR: 安卓 9 以下无 root 无法关机；可长按实体电源键";
    }

    //==================================================================
    // 点击 / 滑动 / 长按 / 文字
    //==================================================================
    public String tap(int x, int y) {
        HtAccessibility a = HtAccessibility.get();
        if (a == null) return "ERR: 无障碍服务未开启，无法点击";
        return a.tap(x, y) ? "OK(点击)" : "ERR: 点击手势失败";
    }

    public String swipe(int x1, int y1, int x2, int y2, int ms) {
        HtAccessibility a = HtAccessibility.get();
        if (a == null) return "ERR: 无障碍服务未开启，无法滑动";
        return a.swipe(x1, y1, x2, y2, ms) ? "OK(滑动)" : "ERR: 滑动手势失败";
    }

    public String longPress(int x, int y) {
        HtAccessibility a = HtAccessibility.get();
        if (a == null) return "ERR: 无障碍服务未开启，无法长按";
        return a.longPress(x, y, 800) ? "OK(长按)" : "ERR: 长按需在 API24+ 使用";
    }

    public String inputText(String text) {
        return sendByChannel(text, false);
    }

    /**
     * 实时同步输入：把焦点输入框的文本**整段替换**为 text。
     *
     * 为什么要单独一条命令：无 root 下 KEYCODE_DEL(67) 属于系统级按键，注入会被系统拒绝，
     * 「回删」根本删不掉字；而无障碍 ACTION_SET_TEXT 是整体替换语义，
     * 新增/删除/中间插入都能一次处理，且天然不会出现「多请求并发导致字符错序」。
     *
     * 兼容：无障碍不可用时退化为追加通道（只能新增，删不掉），并返回明确提示。
     */
    public String setInputText(String text) {
        String t = text == null ? "" : text;
        if (HtAccessibility.isReady() && HtAccessibility.setTextExact(t)) {
            return "OK(已同步输入框 " + t.length() + " 字)";
        }
        String r = sendByChannel(t, true);
        return r + "（无障碍不可用，仅追加，删除无效）";
    }

    /**
     * 按「输入通道」配置把文本送出去（数字键与文字输入共用）。
     * channel: 0=仅内置输入法 1=仅第三方广播(Trime) 2=两者都发。
     * 无障碍追加始终作为补充通道尝试，但结果以广播/输入法是否发出为准。
     */
    private String sendByChannel(String text, boolean append) {
        int ch = Prefs.inputChannel(ctx);
        boolean sent = false;
        String via = "";
        // 内置输入法：广播交给 HtIme 用 InputConnection.commitText 上屏
        if (ch == 0 || ch == 2) {
            HtIme.inputText(ctx, text);
            sent = true;
            via = "内置输入法";
        }
        // 第三方输入法广播（Trime Commit_tasker 等）
        if (ch == 1 || ch == 2) {
            boolean ok = ExternalIme.commit(ctx, text);
            if (ok) {
                sent = true;
                via = via.isEmpty() ? "第三方输入法" : via + "+第三方输入法";
            }
        }
        // 无障碍追加作为补充（有焦点输入框时更稳，尤其多位数字不覆盖）
        if (append) {
            HtAccessibility a = HtAccessibility.get();
            if (a != null) a.appendText(text);
        }
        if (sent) return "OK(输入 " + text + " via " + via + ")";
        return "ERR: 未配置可用的输入通道";
    }

    //==================================================================
    // 应用：列表 / 打开 / 关闭
    //==================================================================
    /**
     * 应用列表。
     * filter 语义（由 CommandDispatcher 解析后传入 mode/keyword）：
     *   mode 0=第三方(默认) 1=系统 2=全部；keyword 非空则按名称/包名模糊过滤。
     * 返回每行 "名称 包名"，兼容客户端 parseAppList（按含点包名提取）。
     */
    public String listApps(int mode, String keyword) {
        try {
            PackageManager pm = ctx.getPackageManager();
            List<PackageInfo> pkgs = pm.getInstalledPackages(0);
            String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.US);
            final Collator coll = Collator.getInstance(Locale.CHINA);
            List<String> lines = new ArrayList<String>();
            for (PackageInfo pi : pkgs) {
                ApplicationInfo ai = pi.applicationInfo;
                if (ai == null) continue;
                boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        || (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                if (mode == 0 && sys) continue;   // 仅第三方
                if (mode == 1 && !sys) continue;  // 仅系统
                String label = "";
                try {
                    label = pm.getApplicationLabel(ai).toString();
                } catch (Throwable ignored) {
                }
                if (label.isEmpty()) label = pi.packageName;
                // 关键字过滤：名称或包名包含（不区分大小写）
                if (kw.length() > 0
                        && !label.toLowerCase(Locale.US).contains(kw)
                        && !pi.packageName.toLowerCase(Locale.US).contains(kw)) continue;
                lines.add(label + " " + pi.packageName);
            }
            Collections.sort(lines, new Comparator<String>() {
                public int compare(String a, String b) {
                    return coll.compare(a, b);
                }
            });
            if (lines.isEmpty()) return "ERR: 未找到匹配的应用";
            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append('\n');
            return sb.toString();
        } catch (Throwable t) {
            return "ERR: 获取应用列表失败 " + t;
        }
    }

    /** 兼容旧调用：第三方应用列表。 */
    public String listApps() {
        return listApps(0, "");
    }

    public String openApp(String spec) {
        String raw = spec == null ? "" : spec.trim();
        if (raw.length() == 0) return "ERR: 包名不能为空";

        // root：monkey 最稳，不受后台启动限制
        if (Shell.hasRoot()) {
            String r = Shell.exec("monkey -p '" + raw + "' -c android.intent.category.LAUNCHER 1", 6000);
            String low = r.toLowerCase(java.util.Locale.US);
            if (low.contains("error") || low.contains("failure") || low.contains("no activities")) {
                Shell.exec("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p '" + raw + "'", 6000);
            }
            return "OK(打开 " + raw + ")";
        }

        // ===== 无 root =====
        // 关键修复：MIUI/国产 ROM 拦截后台 startActivity 时「不抛异常」，
        // 所以旧逻辑直接 return OK 会误报。这里改为：无障碍优先启动 + 前台事件验证。
        PackageManager pm = ctx.getPackageManager();
        Intent it;
        int slash = raw.indexOf('/');
        if (slash > 0) {
            // 完整组件：com.pkg/.Activity 或 com.pkg/com.pkg.Activity
            String pkg = raw.substring(0, slash);
            String act = raw.substring(slash + 1);
            if (act.startsWith(".")) act = pkg + act;
            it = new Intent(Intent.ACTION_MAIN);
            it.setComponent(new ComponentName(pkg, act));
        } else {
            String pkg = raw;
            it = pm.getLaunchIntentForPackage(pkg);
            if (it == null) {
                // TV 应用常见：LEANBACK 入口
                it = new Intent(Intent.ACTION_MAIN);
                it.addCategory("android.intent.category.LEANBACK_LAUNCHER");
                it.setPackage(pkg);
                if (pm.resolveActivity(it, 0) == null) {
                    it = new Intent(Intent.ACTION_MAIN);
                    it.addCategory(Intent.CATEGORY_LAUNCHER);
                    it.setPackage(pkg);
                }
            }
            if (it == null || pm.resolveActivity(it, 0) == null) {
                return "ERR: 找不到应用入口 " + pkg + "（可试「包名/Activity」完整组件）";
            }
        }
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        it.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        String target = it.getComponent() != null
                ? it.getComponent().getPackageName() : raw;

        // 启动前若目标已在前台，直接成功（避免验证误判）
        if (target.equals(HtAccessibility.lastForegroundPkg())) {
            return "OK(已在前台 " + target + ")";
        }

        Throwable lastErr = null;
        boolean called = false;
        // 首选：无障碍服务上下文启动——它是系统绑定服务，多数 ROM 对它的后台启动更宽松
        HtAccessibility acc = HtAccessibility.get();
        if (acc != null) {
            try {
                acc.startActivity(it);
                called = true;
                L.i("openApp: 经无障碍服务上下文启动 " + target);
            } catch (Throwable t) {
                lastErr = t;
                L.w("openApp: 无障碍启动异常 " + t);
            }
        }
        // 回退：应用上下文
        if (!called) {
            try {
                ctx.startActivity(it);
                called = true;
                L.i("openApp: 经应用上下文启动 " + target);
            } catch (Throwable t) {
                lastErr = t;
                L.w("openApp: 应用上下文启动异常 " + t);
            }
        }
        if (!called) {
            return "ERR: 启动请求失败 " + (lastErr == null ? "" : lastErr);
        }

        // 真实验证：等目标应用窗口到前台（收到事件立即返回，最多 2.5 秒）
        if (HtAccessibility.waitForForeground(target, 2500)) {
            return "OK(已打开 " + target + ")";
        }

        // 未确认到前台——给出可执行引导，不再误报 OK
        L.w("openApp 未确认到前台: " + target + "（最近前台=" + HtAccessibility.lastForegroundPkg() + "）");
        return "ERR: 已发出启动请求但「" + target + "」未到前台，后台启动被系统拦截。请给本 App 开启"
                + "「后台弹出界面 / 自启动 / 关联启动」权限（主界面「权限设置」按钮可直达）。";
    }

    /**
     * 无 root 关闭应用。
     *
     * 核心思路（比「跳设置页点强行停止」体验好得多）：
     *   killBackgroundProcesses 只对**后台**进程有效，前台应用会被系统直接忽略。
     *   所以前台应用只需**先按 HOME 回桌面**让它退到后台，再结束进程即可——
     *   不用跳系统「应用详情」页、不闪设置界面、也不需要无障碍去点按钮。
     *
     * 顺序：
     *   1) 后台应用 → 直接 killBackgroundProcesses（静默，瞬间完成）
     *   2) 前台应用 → HOME 回桌面 → 等它离开前台 → kill（必要时补一刀）
     *   3) 仍关不掉（ROM 限制 / 应用有前台服务）→ 回退无障碍「强行停止」
     */
    public String closeApp(String pkg) {
        pkg = pkg == null ? "" : pkg.trim();
        if (pkg.length() == 0) return "ERR: 应用关 需要包名";

        boolean wasFg = pkg.equals(HtAccessibility.lastForegroundPkg());

        // 1) 目标不在前台：直接结束后台进程（静默）
        if (!wasFg) {
            String e = killBg(pkg);
            if (e == null) {
                sleep(150);
                // 前台缓存可能不准（刚重启服务还没收到窗口事件）：若它其实在前台，继续走 HOME 流程
                if (!pkg.equals(HtAccessibility.lastForegroundPkg())) {
                    return "OK(已结束后台进程 " + pkg + ")";
                }
                L.i("kill 后目标仍在前台，前台缓存不准，改走 HOME 流程: " + pkg);
            } else {
                L.w("killBackgroundProcesses 异常，尝试 HOME 流程: " + e);
            }
        }

        // 2) 前台应用：先回桌面让它变后台，再结束进程
        if (HtAccessibility.isReady() && HtAccessibility.goHome()) {
            boolean left = waitLeaveForeground(pkg, 1600);
            L.i("目标已离开前台=" + left + "，当前前台=" + HtAccessibility.lastForegroundPkg());
            killBg(pkg);
            // 部分 ROM 在切后台过渡期会忽略第一次 kill，隔一会补一刀
            sleep(320);
            killBg(pkg);
            sleep(280);

            String now = HtAccessibility.lastForegroundPkg();
            if (!pkg.equals(now)) {
                L.i("关闭成功（HOME + 结束后台进程）: " + pkg);
                return "OK(已回桌面并结束 " + pkg + ")";
            }
            L.w("回桌面后目标仍在前台，回退无障碍「强行停止」: " + pkg);
        } else {
            L.w("HOME 不可用（无障碍未连接），回退无障碍「强行停止」");
        }

        // 3) 后备：无障碍「强行停止」（跳应用详情页点按钮，会短暂闪一下设置界面）
        if (HtAccessibility.isReady()) {
            L.i("改用无障碍「强行停止」关闭: " + pkg);
            boolean stopped = HtAccessibility.forceStopBySettings(ctx, pkg);
            if (stopped) {
                return "OK(已强行停止 " + pkg + ")";
            }
            return "ERR: 已打开应用详情页但未点中「强行停止」（ROM 文案可能是「强制停止/结束运行」）。"
                    + "请确认无障碍服务处于开启状态";
        }
        return "ERR: 关闭应用失败：前台应用需无障碍服务（HOME + 结束后台进程）";
    }

    /** 结束后台进程；返回 null 表示已发起，否则返回异常文本。 */
    private String killBg(String pkg) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            am.killBackgroundProcesses(pkg);
            L.i("killBackgroundProcesses 已请求: " + pkg);
            return null;
        } catch (Throwable t) {
            L.w("killBackgroundProcesses 失败: " + t);
            return String.valueOf(t);
        }
    }

    /** 等目标包名不再处于前台（HOME 按下后，系统需要几百毫秒切换）。 */
    private static boolean waitLeaveForeground(String pkg, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (!pkg.equals(HtAccessibility.lastForegroundPkg())) return true;
            sleep(80);
        }
        return false;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    /** 输入法：无 root 无法静默切换，弹出系统选择器让用户点选。 */
    public String switchIme(String arg) {
        try {
            Intent it = new Intent("android.settings.INPUT_METHOD_SETTINGS");
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(it);
            return "OK(已打开输入法设置，请手动选择)";
        } catch (Throwable t) {
            return "ERR: 打开输入法设置失败 " + t;
        }
    }
}
