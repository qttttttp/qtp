package com.htserver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机自启，保证电视端重启后遥控服务仍可用。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        HtService.start(context);
    }
}
