package com.htserver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 通知栏「点击通知」的接收器：停止服务并退出应用进程。
 * 用户下拉点击常驻通知即可一键关闭服务端（等价于停止服务 + 退出 App）。
 */
public class StopReceiver extends BroadcastReceiver {
    public static final String ACTION_STOP = "com.htserver.STOP";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_STOP.equals(intent.getAction())) return;
        L.i("用户点击通知，停止服务并退出");
        try {
            context.stopService(new Intent(context, HtService.class));
        } catch (Throwable t) {
            L.w("停止服务失败: " + t);
        }
        // 结束主界面（如在前台）
        try {
            if (MainActivity.instance != null) MainActivity.instance.finish();
        } catch (Throwable ignored) {}
        // 退出整个进程，确保服务/无障碍/输入法不再驻留
        try {
            android.os.Process.killProcess(android.os.Process.myPid());
        } catch (Throwable ignored) {
            System.exit(0);
        }
    }
}
