package com.htserver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机自启，保证电视端重启后遥控服务仍可用。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Prefs.userStopped(context)) { L.i("用户已从通知栏退出，跳过开机自启"); return; }
        HtService.start(context);
        try {
            final Context app = context.getApplicationContext();
            new Thread(new Runnable() {
                public void run() {
                    try { Thread.sleep(12000L); } catch (Throwable ignored) {}
                    try { AutoStart.enforce(app); } catch (Throwable ignored) {}
                }
            }).start();
        } catch (Throwable ignored) {}
    }
}
