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
    public volatile RootEnv env;
    public volatile CommandDispatcher dispatcher;

    private CmdServer cmdServer;
    private ImageServer imgServer;
    private volatile boolean inited = false;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        // 必须最先调用：Android 8+ 要求前台服务 5 秒内调用 startForeground
        startForeground(1, buildNotification());

        // 构建标记：用于确认安装的 APK 是否为最新版（旧版日志里没有这一行）。
        L.i("======== ht服务端构建 2025-12-11c ========");
        L.i("包含：自动申请截屏授权 / 固定投影保活 / 可选单端口 / 初始化移出主线程 / 主界面压缩留白");
        L.i("服务启动，后台检测设备能力（不阻塞主线程，避免被系统判 App Freeze）…");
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
            startServers();
            inited = true;
        } catch (Throwable t) {
            L.e("服务初始化失败: " + t);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (inited && cmdServer == null && imgServer == null) startServers();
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
        boolean singlePort = (cmdPort == imgPort);
        try {
            // 单端口模式：命令服务顺带处理 /shot 与 /file/Download/*，不再单独监听图片端口
            ImageServer router = singlePort
                    ? new ImageServer(imgPort, d.shotDir(), d) : null;
            cmdServer = new CmdServer(cmdPort, d, router);
            cmdServer.start();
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

    private synchronized void stopServers() {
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
        startServers();
    }

    @Override
    public void onDestroy() {
        stopServers();
        instance = null;
        L.i("服务已停止");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification buildNotification() {
        int smallIcon = statIcon();
        PendingIntent pi = stopPendingIntent();
        String text = "IP " + localIp() + " · 端口 " + Prefs.cmdPort(this)
                + " · 点击退出";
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

    private String localIp() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return "未知";
            int i = wm.getConnectionInfo().getIpAddress();
            if (i == 0) return "未连WiFi";
            return String.format(Locale.US, "%d.%d.%d.%d",
                    i & 0xff, (i >> 8) & 0xff, (i >> 16) & 0xff, (i >> 24) & 0xff);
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
