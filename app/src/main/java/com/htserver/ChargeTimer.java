package com.htserver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 拔电延时关机：插电时后台监测充电状态，一旦检测到「拔电」（从充电变为未充电），
 * 等待 5 分钟，然后弹出关机提示通知；提示后 60 秒内用户可点「取消关机」中止，
 * 若未取消则执行关机（reboot -p，需 root）。
 *
 * <p>状态机：
 * <pre>
 *   监测中 → 检测到拔电 → [等待 5 分钟] → 发提示通知 → [提示后 60 秒可取消] → 关机
 *                          ↑                     ↑
 *                  重新插电则取消           用户点取消或重新插电则中止
 * </pre>
 *
 * <p>充电判断：遍历 {@code /sys/class/power_supply/<name>/status}，任一含 "Charging" 即视为充电中，
 * 兼容各厂商（华为 hw_power 之外的 battery 节点也能命中）。
 */
public final class ChargeTimer {
    /** 提示通知 ID（与常驻服务通知区分）。 */
    private static final int NOTIF_CODE = 9001;
    /** 拔电后等待多久才提示关机。 */
    private static final long UNPLUG_GRACE_MS = 5 * 60 * 1000L;
    /** 提示发出后，留给用户取消的缓冲时间。 */
    private static final long PROMPT_GRACE_MS = 60 * 1000L;
    /** 轮询间隔。 */
    private static final long POLL_MS = 10 * 1000L;

    private static Context sCtx;
    private static Thread worker;
    private static volatile boolean running = false;
    private static volatile boolean active = false;        // 是否已进入拔电倒计时
    private static volatile boolean wasCharging = false;  // 上一轮的充电状态
    private static volatile boolean shuttingDown = false;
    private static volatile long unplugAt = 0L;
    private static volatile long promptAt = 0L;
    private static volatile long shutdownAt = 0L;
    // v83: 连续未插电的轮询次数 —— 满电后 status 变 Full / Not charging / online=0 时抖动，需连续确认才判拔电
    private static volatile int unplugHits = 0;

    private ChargeTimer() {}

    /** 开关是否开启（持久化）。 */
    public static boolean enabled(Context c) {
        return Prefs.chargeShutdown(c);
    }

    /** 开启/关闭；开启即启动监测，关闭即停止并清除提示。 */
    public static void setEnabled(Context c, boolean v) {
        Prefs.setChargeShutdown(c, v);
        if (v) start(c);
        else stop("已关闭拔电关机");
    }

    /** 状态文案，用于命令/界面显示。 */
    public static String status() {
        if (shuttingDown) return "关机执行中";
        if (active) {
            long t = System.currentTimeMillis();
            if (t < promptAt) return "已拔电，等待提示（剩余 " + ((promptAt - t) / 1000) + " 秒）";
            return "已提示，剩余 " + Math.max(0, (shutdownAt - t) / 1000) + " 秒关机";
        }
        return "关闭";
    }

    /** 启动监测（幂等）。 */
    public static void start(Context ctx) {
        if (ctx != null) sCtx = ctx.getApplicationContext();
        if (running) return;
        running = true;
        wasCharging = charging();
        worker = new Thread(new Runnable() {
            public void run() { loop(); }
        }, "ht-chargetimer");
        worker.setDaemon(true);
        worker.start();
        L.i("拔电关机监测已启动（当前充电=" + wasCharging + "）");
    }

    /** 停止监测并清除提示。 */
    public static void stop(String why) {
        running = false;
        active = false;
        unplugHits = 0;
        unplugAt = promptAt = shutdownAt = 0L;
        removeNotification();
        if (worker != null) {
            try { worker.interrupt(); } catch (Throwable ignored) {}
            worker = null;
        }
        if (why != null) L.i(why);
    }

    /** 取消当前倒计时但继续监测（重新插电 / 用户点取消）。 */
    public static void cancelCountdown() {
        active = false;
        unplugHits = 0;
        unplugAt = promptAt = shutdownAt = 0L;
        removeNotification();
        L.i("已取消关机倒计时，继续监测");
    }

    private static void loop() {
        while (running) {
            try { Thread.sleep(POLL_MS); } catch (InterruptedException e) { break; }
            try { poll(); } catch (Throwable t) { L.w("拔电关机监测异常: " + t); }
        }
    }

    private static void poll() {
        boolean now = charging();
        long t = System.currentTimeMillis();
        if (active) {
            if (now) {
                // 重新插电：中止
                wasCharging = true;
                unplugHits = 0;
                cancelCountdown();
                L.i("已重新插电，取消关机");
            } else if (t >= shutdownAt) {
                doShutdown();
            } else if (t >= promptAt) {
                updateReminder(t);
            }
        } else {
            // v83b: 防抖 —— 只有确定「插着电」才清零；未插电时从 wasCharging 起连续计数
            if (now) {
                unplugHits = 0;
                if (!wasCharging) L.i("检测到重新插电");
            } else if (wasCharging || unplugHits > 0) {
                unplugHits++;
                if (unplugHits >= 2) {
                    active = true;
                    unplugHits = 0;
                    unplugAt = t;
                    promptAt = t + UNPLUG_GRACE_MS;
                    shutdownAt = promptAt + PROMPT_GRACE_MS;
                    L.i("检测到拔电（连续 2 轮确认未插电），5 分钟后将提示关机");
                }
            }
            wasCharging = now;
        }
    }

    /**
     * v83: 是否「插着电源」。
     * 满电 100% 后系统会停充：status 从 Charging 变 Full / Not charging，online 也可能变 0，
     * 旧逻辑只看 *Charging*，会把满电停充误判成拔电 → 5 分钟后关机。
     * 现在满足任一条件即算插着电：
     *   - 任一 power_supply 的 online == 1（Mains/USB/Wireless 在位）；
     *   - 任一 status 含 Charging；
     *   - 任一 status == Full（满电停充，仍然插着）；
     *   - 没有可读的 online 节点时，status == Not charging 也算插着（华为等关停充电路径仍插电）。
     */
    /** v97: 读任一 power_supply 节点的 current_now（微安，正=进电）。读不到返回 -1。 */
    private static long batteryCurrentNow(java.io.File[] dirs) {
        if (dirs == null) return -1;
        for (int i = 0; i < dirs.length; i++) {
            if (dirs[i] == null) continue;
            java.io.File f = new java.io.File(dirs[i], "current_now");
            if (!f.exists()) continue;
            try {
                String v = readSmall(f);
                if (v != null && v.length() > 0) return Long.parseLong(v.trim());
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    public static boolean charging() {
        try {
            java.io.File root = new java.io.File("/sys/class/power_supply");
            java.io.File[] dirs = root.listFiles();
            if (dirs != null) {
                boolean anyOnlineOn = false;
                boolean anyCharging = false, anyFull = false, anyNotCharging = false, anyDischarging = false;
                for (java.io.File d : dirs) {
                    // v98: skip battery dirs; online=1 means battery present, not charger present
                    String dname = d.getName();
                    if (dname.equals("Battery") || dname.endsWith("_battery")) continue;
                    java.io.File online = new java.io.File(d, "online");
                    if (online.exists()) {
                        String on = readSmall(online);
                        if ("1".equals(on)) anyOnlineOn = true;
                    }
                    java.io.File st = new java.io.File(d, "status");
                    if (st.exists()) {
                        String v = readSmall(st);
                        if (v != null) {
                            if (v.contains("Charging")) anyCharging = true;
                            else if ("Full".equals(v)) anyFull = true;
                            else if ("Not charging".equals(v)) anyNotCharging = true;
                            else if (v.contains("Discharging")) anyDischarging = true;
                        }
                    }
                }
                // v97: Not charging 不再直接当「插着电」——部分机型拔掉充电线后 status 也报
                // Not charging，导致拔电永远检测不到（v83b 的回归）。
                // 现在：充电中/online=1/Full 才算插着；Discharging 或 Not charging 一律按拔电，
                // 除非电池 current_now 明显为正（仍在进电）。
                if (anyCharging) return true;
                if (anyOnlineOn) return true;
                if (anyFull) return true;
                if (anyDischarging) return false;
                if (anyNotCharging) {
                    long cur = batteryCurrentNow(dirs);
                    return cur > 0;
                }
                return false;
            }
        } catch (Throwable ignored) {}
        // 兜底：直接读失败时走 shell
        try {
            String cmd = "for d in /sys/class/power_supply/*/; do b=$(basename $d); [ $b = Battery -o $b = hisi_bk_battery ] && continue; "
                    + "o=$(cat $d/online 2>/dev/null); s=$(cat $d/status 2>/dev/null); "
                    + "case \"$o\" in 1) echo Y; exit 0;; esac; "
                    + "case \"$s\" in *Charging*|Full|*Not*charging*) echo Y; exit 0;; esac; "
                    + "done";
            String out = Shell.exec(cmd, 4000);
            return out != null && out.contains("Y");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 该设备是否被系统认定为纯电池/充电节点（仅用于调试）。 */
    private static String readSmall(java.io.File f) {
        java.io.BufferedReader br = null;
        try {
            br = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            String l = br.readLine();
            return l == null ? null : l.trim();
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (br != null) br.close(); } catch (Throwable ignored) {}
        }
    }

    private static void doShutdown() {
        if (shuttingDown) return;
        shuttingDown = true;
        active = false;
        L.i("提示后未取消，执行关机");
        Shell.exec("reboot -p", 5000);
        running = false;
    }

    private static void updateReminder(long t) {
        long remain = (shutdownAt - t) / 1000;
        if (remain < 0) remain = 0;
        if (sCtx == null) return;
        NotificationManager nm = (NotificationManager) sCtx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_CODE, buildNotif(remain));
    }

    private static void removeNotification() {
        if (sCtx == null) return;
        NotificationManager nm = (NotificationManager) sCtx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTIF_CODE);
    }

    private static Notification buildNotif(long remain) {
        int icon = android.R.drawable.ic_dialog_alert;
        String text = remain > 0
                ? ("拔电已满 5 分钟，将在 " + remain + " 秒后关机，点此取消")
                : "即将关机，点此取消";
        Intent ci = new Intent(sCtx, ChargeCancelReceiver.class);
        ci.setAction(ChargeCancelReceiver.ACTION_CANCEL);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(sCtx, NOTIF_CODE + 1, ci, flags);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("htcharge", "拔电关机提醒",
                    NotificationManager.IMPORTANCE_HIGH);
            NotificationManager nm = (NotificationManager) sCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
            return new Notification.Builder(sCtx, "htcharge")
                    .setSmallIcon(icon)
                    .setContentTitle("拔电关机提醒")
                    .setContentText(text)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
        }
        return new Notification.Builder(sCtx)
                .setSmallIcon(icon)
                .setContentTitle("拔电关机提醒")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
