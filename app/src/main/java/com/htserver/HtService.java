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

/** 常驻前台服务：启动 8765 命令服务 + 8888 图片服务。 */
public class HtService extends Service {
    public static HtService instance;
    public RootEnv env;
    public CommandDispatcher dispatcher;

    private CmdServer cmdServer;
    private ImageServer imgServer;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        // 必须最先调用：Android 8+ 要求前台服务 5 秒内调用 startForeground
        startForeground(1, buildNotification());

        // 构建标记：用于确认安装的 APK 是否为最新版（旧版日志里没有这一行）。
        L.i("======== ht服务端构建 2025-12-10d ========");
        L.i("包含：截屏Handler主线程修复(registerCallback不传null) / screencap优先 / 授权死循环修复 / 前台读剪贴板 / 命令截图锁分离");
        L.i("服务启动，开始检测设备能力…");
        // 恢复上次的截屏授权（MediaProjection）
        try {
            if (android.os.Build.VERSION.SDK_INT >= 21) CaptureManager.restore(this);
        } catch (Throwable t) {
            L.w("恢复截屏授权失败: " + t);
        }
        env = new RootEnv();
        env.detect(this);
        dispatcher = new CommandDispatcher(this, env);
        startServers();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (cmdServer == null && imgServer == null) startServers();
        return START_STICKY; // 被系统杀掉后尝试重启
    }

    private void startServers() {
        stopServers();
        if (dispatcher == null) {
            env = new RootEnv();
            env.detect(this);
            dispatcher = new CommandDispatcher(this, env);
        }
        int cmdPort = Prefs.cmdPort(this);
        int imgPort = Prefs.imgPort(this);
        try {
            cmdServer = new CmdServer(cmdPort, dispatcher);
            cmdServer.start();
        } catch (Exception e) {
            L.e("命令端口 " + cmdPort + " 启动失败: " + e);
            cmdServer = null;
        }
        try {
            imgServer = new ImageServer(imgPort, dispatcher.shotDir(), dispatcher);
            imgServer.start();
        } catch (Exception e) {
            L.e("图片端口 " + imgPort + " 启动失败: " + e);
            imgServer = null;
        }
    }

    private void stopServers() {
        if (cmdServer != null) {
            cmdServer.stop();
            cmdServer = null;
        }
        if (imgServer != null) {
            imgServer.stop();
            imgServer = null;
        }
    }

    /** 端口配置变化后由界面调用，重建两个 HTTP 服务。 */
    public void restartServers() {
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
