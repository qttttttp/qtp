package com.htserver;

import android.service.notification.NotificationListenerService;

/**
 * 只为一个目的存在的通知监听服务：拿到「通知使用权」后，
 * 系统才允许调用 {@code MediaSessionManager.getActiveSessions()}。
 *
 * 有了它就能直接操控正在播放的 OK影视/FongMi 的 MediaSession——
 * 播放/暂停、快进/快退、上下集、倍速，全走标准媒体 API，
 * 不需要 root，也不需要注入 KEYCODE_DPAD_*。
 *
 * 本身不读取任何通知内容。
 */
public class HtNotificationListener extends NotificationListenerService {
    @Override
    public void onListenerConnected() {
        L.i("通知使用权已连接（可用媒体会话控制播放器）");
    }

    @Override
    public void onListenerDisconnected() {
        L.w("通知使用权已断开");
    }
}
