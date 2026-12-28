package com.htserver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.util.Locale;

/**
 * 常驻前台服务：启动命令服务 + 图片服务。
 *
 * 初始化（能力检测、创建分发器、绑定端口）全部放在后台线程：
 * onCreate 是主线程，旧实现里 {@code env.detect()} 会连续 exec 四条 shell 命令
 * （无 root 时 su 探测还要等超时），最坏能阻塞主线程十几秒。华为/海思的
 * iawared + AppFreeze 判定会把「input 事件 5 秒内没被主线程消费」的进程直接
 * 冻结（日志里的 {@code App freeze timeout expired}），随后 hibernation 关掉
 * 该进程所有 socket——表现就是「一启动就闪退、HTTP 端口突然断开」。
 * startForeground 仍放在第一行，满足 Android 8+ 的 5 秒要求。
 */
public class HtService extends Service {
    public static HtService instance;
    /** 供其他组件安全取当前服务实例（未启动时返回 null）。 */
    public static HtService get() { return instance; }
    /** 供 ApkProvider（content Uri）访问文件仓库；由 initAll 赋值。 */
    public static volatile FileManager sFileManager;
    public volatile RootEnv env;
    public volatile CommandDispatcher dispatcher;

    private CmdServer cmdServer;
    /** DLNA/UPnP 投屏接收端（DMR），收到地址后转交播放器。 */
    private volatile DmServer dmServer;
    private ImageServer imgServer;
    private volatile boolean inited = false;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private volatile boolean watchdogOn = true;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        // 必须最先调用：Android 8+ 要求前台服务 5 秒内调用 startForeground
        startForeground(1, buildNotification());

        // 构建标记：用于确认安装的 APK 是否为最新版（旧版日志里没有这一行）。
        L.i("======== ht服务端构建 2025-12-12r ========");
        L.i("包含：文件仓库(chunked上传/绝对路径回执/sdcard全盘/apk安装) / 媒体会话控制 / 亮屏(来电式全屏通知) / 自动截屏授权 / 固定保活 / 单端口 / 端口自愈");
        L.i("服务启动，后台检测设备能力（不阻塞主线程，避免被系统判 App Freeze）…");
        startWatchdog();
        new Thread(new Runnable() {
            public void run() { initAll(); }
        }, "ht-init").start();
    }

    /** 后台初始化：恢复授权 → 能力检测 → 建分发器 → 起端口。全部只跑一次。 */
    private synchronized void initAll() {
        if (inited) return;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 21) CaptureManager.restore(this);
        } catch (Throwable t) {
            L.w("恢复截屏授权失败: " + t);
        }
        try {
            RootEnv e = new RootEnv();
            e.detect(this);
            env = e;
            dispatcher = new CommandDispatcher(this, e);
            sFileManager = dispatcher.fileManager();
            // 不在这里直接 startServers()：
            // 只有「有局域网 IP」时才应该起端口（WiFi 未连、热点未开时
            // 监听起来也没人能连，白耗电）。由端口巡检（每 15 秒）
            // 发现有 IP 后再起。
            inited = true;
            acquireLocks();
            // 拔电延时关机：开关打开时启动监测（后台线程，不卡初始化）
            try {
                if (ChargeTimer.enabled(this)) {
                    ChargeTimer.start(this);
                    L.i("已恢复拔电关机监测（开关=开）");
                }
            } catch (Throwable t) {
                L.w("启动拔电关机监测失败: " + t);
            }
            if (LanNet.hasIp()) {
                startServers();
            } else {
                L.i("尚无局域网 IP（WiFi 未连/热点未开），等有 IP 后自动拉起服务");
            }
            // 开机自启 sh 脚本：在后台跑，不卡此处初始化
            try {
                final Context ctx0 = this;
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            String r = BootSh.runIfEnabled(ctx0);
                            L.i("开机脚本执行: " + r);
                        } catch (Throwable t) {
                            L.w("开机脚本异常: " + t);
                        }
                    }
                }, "ht-bootsh").start();
            } catch (Throwable t) {
                L.w("开机脚本启动失败: " + t);
            }
        } catch (Throwable t) {
            L.e("服务初始化失败: " + t);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // START_STICKY 会让系统重新拉起服务；若用户是从通知栏主动退出的，就不要复活
        if (intent == null && Prefs.userStopped(this)) {
            L.i("用户已退出，不再被系统自动拉起");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null) Prefs.setUserStopped(this, false);
        if (inited && cmdServer == null && imgServer == null && LanNet.hasIp()) startServers();
        return START_STICKY; // 被系统杀掉后尝试重启
    }

    private synchronized void startServers() {
        stopServers();
        CommandDispatcher d = dispatcher;
        if (d == null) {
            L.w("分发器尚未就绪，端口等初始化完成后启动");
            return;
        }
        int cmdPort = Prefs.cmdPort(this);
        int imgPort = Prefs.imgPort(this);
        boolean singlePort = true; // 图片服务并入命令端口，不再单独监听 8888
        try {
            // 单端口模式：命令服务顺带处理 /shot 与 /file/Download/*，不再单独监听图片端口
            ImageServer router = singlePort
                    ? new ImageServer(imgPort, d.shotDir(), d) : null;
            cmdServer = new CmdServer(cmdPort, d, router);
            cmdServer.start();
            // 命令端口起来后再起 DLNA，避免端口冲突时整块启动失败
            startDlna();
            if (singlePort) L.i("单端口模式：命令与图片共用 :" + cmdPort);
        } catch (Exception e) {
            L.e("命令端口 " + cmdPort + " 启动失败: " + e);
            cmdServer = null;
        }
        if (!singlePort) {
            try {
                imgServer = new ImageServer(imgPort, d.shotDir(), d);
                imgServer.start();
            } catch (Exception e) {
                L.e("图片端口 " + imgPort + " 启动失败: " + e);
                imgServer = null;
            }
        }
    }

    /**
     * 保活：与 Tasker 同一套机制——仅靠「前台服务 + 常驻通知」，
     * 不再常驻持 PARTIAL_WAKE_LOCK / WiFi HighPerf 锁。
     *
     * <p>原因（2023-12 在 123.8 实测）：旧实现一直 acquire() 不释放，
     * 19 小时里持有唤醒锁 19h30m（dumpsys power: ACQ LONG），
     * mHoldingWakeLockSuspendBlocker=true → CPU 从不能休眠，
     * 待机耗电大幅上升（batterystats：uid 10219 wakelock=127mAh）。
     *
     * <p>为什么不需要锁：前台服务（startForeground）足以让进程不被回收、
     * socket 保持 listen；屏幕熄灭后 CPU 休眠，但 WiFi 收到 TCP 包会唤醒 CPU，
     * 命令仍能被处理（Tasker 的 HTTP 服务就是这么做：
     * 同一台机 19.5 小时仅消耗 0.446 秒唤醒锁、整体 0.694mAh）。
     */
    private void acquireLocks() {
        // 故意不 acquire()：仅保留前台服务 + 通知的保活机制。
        L.i("保活：仅前台服务+通知（与 Tasker 同机制），不持唤醒锁（省电）");
    }

    private void releaseLocks() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignored) {}
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Throwable ignored) {}
        wakeLock = null;
        wifiLock = null;
    }

    /**
     * 端口巡检：厂商 hibernation 的 close sockets 会把监听 fd 一起关掉，
     * 此时 accept 线程已退出、端口表面还在但没人 accept（客户端「连上了没响应」）。
     * 每 15 秒检查一次，发现失效就重建监听，用户不用手动点「重启服务」。
     */
    private void startWatchdog() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                L.i("端口巡检已启动（15 秒一次，休眠断连后自动重建）");
                long lastInitTry = 0;
                while (watchdogOn) {
                    try { Thread.sleep(15000); } catch (InterruptedException e) { break; }
                    if (!watchdogOn) break;
                    if (!inited) {
                        // 初始化异常（detect 卡住/端口占用）时别死等，定期重试
                        if (System.currentTimeMillis() - lastInitTry > 15000) {
                            lastInitTry = System.currentTimeMillis();
                            L.w("初始化尚未完成，重试一次…");
                            initAll();
                        }
                        continue;
                    }
                    try {
                        boolean single = Prefs.cmdPort(HtService.this) == Prefs.imgPort(HtService.this);
                        boolean cmdOk = cmdServer != null && cmdServer.isAlive();
                        boolean imgOk = single || (imgServer != null && imgServer.isAlive());
                        boolean hasIp = LanNet.hasIp();
                        if (hasIp) {
                            // 有局域网 IP：没起或已失效 → 重建监听
                            if (!cmdOk || !imgOk) {
                                L.w("端口巡检：命令" + (cmdOk ? "正常" : "失效")
                                        + " / 图片" + (single ? "（单端口）" : (imgOk ? "正常" : "失效"))
                                        + "，正在重建监听…");
                                startServers();
                                if (cmdServer != null && cmdServer.isAlive()) L.i("端口已恢复");
                            }
                        } else if (cmdOk || imgOk) {
                            // 无局域网 IP（WiFi 断开 / 热点关闭）：停掉端口，不白白监听
                            L.w("局域网 IP 已丢失，停止端口监听，等重新有 IP 后再起");
                            stopServers();
                        }
                        updateNotificationIfChanged();
                    } catch (Throwable e) {
                        L.w("端口巡检异常: " + e);
                    }
                }
            }
        }, "ht-watchdog");
        t.setDaemon(true);
        t.start();
    }

    /** 启动 DLNA 投屏接收；端口/开关每次按当前配置取。 */
    private void startDlna() {
        if (!Prefs.dlnaEnabled(this)) {
            L.i("DLNA 投屏接收：已关闭（App 内可开启）");
            return;
        }
        try {
            if (dmServer != null && dmServer.isAlive()) return;
            dmServer = new DmServer(this);
            dmServer.start();
        } catch (Throwable t) {
            L.e("DLNA 启动失败: " + t);
            dmServer = null;
        }
    }

    /** 供界面查询 DLNA 状态与地址。 */
    public DmServer dlna() { return dmServer; }

    /** 供界面切换开关后立即生效。 */
    public void restartDlna() {
        stopDlna();
        startDlna();
    }

    private void stopDlna() {
        try {
            if (dmServer != null) dmServer.stop();
        } catch (Throwable ignored) {}
        dmServer = null;
    }

    private synchronized void stopServers() {
        stopDlna();
        if (cmdServer != null) {
            cmdServer.stop();
            cmdServer = null;
        }
        if (imgServer != null) {
            imgServer.stop();
            imgServer = null;
        }
    }

    /** 端口配置变化后由界面调用，重建 HTTP 服务。 */
    public void restartServers() {
        if (dispatcher == null) {
            new Thread(new Runnable() {
                public void run() { initAll(); }
            }, "ht-init").start();
            return;
        }
        if (!LanNet.hasIp()) {
            L.w("局域网 IP 尚未就绪，端口暂不启动（等 WiFi/热点/有线就绪后自动拉起）");
            return;
        }
        startServers();
    }

    @Override
    public void onDestroy() {
        watchdogOn = false;
        releaseLocks();
        stopServers();
        instance = null;
        L.i("服务已停止");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** NOTIF_TEXT_FIX：通知文本缓存，避免每 15 秒无变化也 notify 一次。 */
    private volatile String lastNotifText = null;

    /** 通知栏 IP 变化时刷新（WiFi 重连 / 热点开关 / 网线插拔）。 */
    private void updateNotificationIfChanged() {
        try {
            String t = "IP " + localIp() + " · 端口 " + Prefs.cmdPort(this) + " · 点击退出";
            if (t.equals(lastNotifText)) return;
            lastNotifText = t;
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(1, buildNotification());
        } catch (Throwable ignored) {}
    }

    private Notification buildNotification() {
        int smallIcon = statIcon();
        PendingIntent pi = stopPendingIntent();
        String text = "IP " + localIp() + " · 端口 " + Prefs.cmdPort(this)
                + " · 点击退出";
        lastNotifText = text;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("htserver", "ht服务端",
                    NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
            return new Notification.Builder(this, "htserver")
                    .setSmallIcon(smallIcon)
                    .setContentTitle("ht服务端运行中")
                    .setContentText(text)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
        }
        return new Notification.Builder(this)
                .setSmallIcon(smallIcon)
                .setContentTitle("ht服务端运行中")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    /** 通知点击 → StopReceiver：停止服务并退出应用。API31+ 需 FLAG_IMMUTABLE。 */
    private PendingIntent stopPendingIntent() {
        Intent it = new Intent(StopReceiver.ACTION_STOP).setPackage(getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(this, 1001, it, flags);
    }

    /** NOTIF_TEXT_FIX：直接用网卡枚举（与端口拉起判定同一口径），
     *  不用 WifiManager.getConnectionInfo().getIpAddress()——Android 8.1+ 已弃用/常返回 0，
     *  会导致「实际有 WiFi（热点/网线同样）但通知仍显示未连WiFi」。 */
    private String localIp() {
        try {
            String ip = LanNet.localIpv4();
            if (ip != null && ip.length() > 0) return ip;
            return "未连WiFi";
        } catch (Throwable t) {
            return "未知";
        }
    }

    /** 通知栏小图标：用自带白色遥控器图标，找不到则回退系统图标。 */
    private int statIcon() {
        try {
            int id = getResources().getIdentifier("ic_stat_notify", "drawable", getPackageName());
            if (id != 0) return id;
        } catch (Throwable ignored) {}
        return android.R.drawable.stat_notify_more;
    }

    /** 供界面启动服务（兼容各版本）。 */
    public static void start(Context c) {
        Intent i = new Intent(c, HtService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception e) {
            L.e("启动服务失败: " + e);
        }
    }
}
