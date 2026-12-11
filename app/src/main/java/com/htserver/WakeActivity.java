package com.htserver;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.Window;
import android.view.WindowManager;

/**
 * 亮屏用的透明空 Activity。
 *
 * 被两条路径拉起：
 *  1) NoRootExecutor 的「来电式全屏通知」fullScreenIntent（安卓9+ 主力）；
 *  2) 旧版的 WakeLock + 直接 startActivity（低版本兜底）。
 *
 * 只点背光不出画面的电视/盒子，需要前台 Activity 携 FLAG_TURN_SCREEN_ON /
 * setTurnScreenOn 才能真正唤醒「屏幕」。本 Activity 全透明、无动画，
 * 1.2 秒后自动 finish，用户只会看到屏幕亮起。
 */
public class WakeActivity extends Activity {
    private final Handler hideHandler = new Handler();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // API27+ 必须在 super 之前设置，确保窗口创建时就带「锁屏显示 + 点亮屏幕」语义
        if (Build.VERSION.SDK_INT >= 27) {
            try { setShowWhenLocked(true); } catch (Throwable t) {}
            try { setTurnScreenOn(true); } catch (Throwable t) {}
        }
        super.onCreate(savedInstanceState);
        applyFlags();
        try {
            // 显式请求无锁屏键盘解锁（部分盒子亮屏后停在 keyguard）
            android.app.KeyguardManager km =
                    (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null) {
                try {
                    android.app.KeyguardManager.KeyguardLock kl = km.newKeyguardLock("htserver:wake");
                    kl.disableKeyguard();
                    hideHandler.postDelayed(new Runnable() {
                        public void run() {
                            try { kl.reenableKeyguard(); } catch (Throwable ignored) {}
                        }
                    }, 1500);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            L.w("亮屏 Activity keyguard 处理失败: " + t);
        }
        scheduleFinish();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        applyFlags();
        scheduleFinish();
    }

    /** 把点亮屏幕相关的窗口 flag 补齐，含 API27 以下的老设备。 */
    private void applyFlags() {
        try {
            Window w = getWindow();
            if (w == null) return;
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                    | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON);
        } catch (Throwable t) {
            L.w("亮屏 Activity 设置窗口标志失败: " + t);
        }
    }

    private void scheduleFinish() {
        hideHandler.removeCallbacksAndMessages(null);
        hideHandler.postDelayed(new Runnable() {
            public void run() { finish(); }
        }, 1200);
    }
}
