package com.htserver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 拔电关机「取消」接收器：通知栏点「取消关机」、命令下发取消、重新插电时触发。
 * 收到后中止倒计时、撤销提示通知。
 */
public class ChargeCancelReceiver extends BroadcastReceiver {
    public static final String ACTION_CANCEL = "com.htserver.CHARGE_CANCEL";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_CANCEL.equals(intent.getAction())) return;
        ChargeTimer.cancelCountdown();
    }
}
