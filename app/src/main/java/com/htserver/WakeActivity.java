package com.htserver;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.WindowManager;

/**
 * 亮屏用的透明空 Activity。
 *
 * 光靠 WakeLock(ACQUIRE_CAUSES_WAKEUP) 在部分电视/盒子上只能点亮背光、HDMI 不出画面；
 * 真正把「屏幕」叫醒需要有一个 Activity 在前台并设置 turnScreenOn。
 * 本 Activity 全透明、无动画、600ms 后自动 finish，用户只会看到屏幕亮起。
 */
public class WakeActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                setTurnScreenOn(true);
                setShowWhenLocked(true);
            }
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                    | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        } catch (Throwable t) {
            L.w("亮屏 Activity 设置失败: " + t);
        }
        new Handler().postDelayed(new Runnable() {
            public void run() { finish(); }
        }, 600);
    }
}
