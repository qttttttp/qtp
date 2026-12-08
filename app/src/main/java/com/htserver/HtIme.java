package com.htserver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.inputmethodservice.InputMethodService;
import android.view.View;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

/**
 * 内置输入法（Tasker / ADBKeyboard 式输入通道）。
 * 服务端 App 把它设为当前输入法后，通过广播把文本交给它，
 * 它用 InputConnection.commitText 上屏——不依赖 root、不依赖 adb。
 * 数字键走这条通道，即使电视界面上"看起来没有输入框"，
 * 只要当前窗口接受了输入法连接，文本就能送进去。
 */
public class HtIme extends InputMethodService {
    /** 发文本上屏的广播 action。 */
    public static final String ACTION_INPUT = "com.htserver.INPUT_TEXT";
    public static final String EXTRA_TEXT = "text";
    /** 清空当前输入框。 */
    public static final String ACTION_CLEAR = "com.htserver.CLEAR_TEXT";

    private static HtIme instance;
    private BroadcastReceiver receiver;
    private boolean registered = false;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        register();
        L.i("内置输入法已创建");
    }

    @Override
    public void onDestroy() {
        unregister();
        instance = null;
        super.onDestroy();
    }

    @Override
    public View onCreateInputView() {
        // 纯广播驱动，不需要可见键盘；返回一个空视图避免系统报错。
        View v = new View(this);
        v.setMinimumWidth(1);
        v.setMinimumHeight(1);
        return v;
    }

    private void register() {
        if (registered) return;
        try {
            receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    String action = intent == null ? "" : intent.getAction();
                    InputConnection ic = getCurrentInputConnection();
                    if (ic == null) return;
                    if (ACTION_CLEAR.equals(action)) {
                        ic.commitText("", 1);
                        return;
                    }
                    String text = intent.getStringExtra(EXTRA_TEXT);
                    if (text != null && text.length() > 0) {
                        // 1 = 光标跟随；逐位追加多位台号不会互相覆盖。
                        ic.commitText(text, 1);
                    }
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(ACTION_INPUT);
            f.addAction(ACTION_CLEAR);
            registerReceiver(receiver, f);
            registered = true;
        } catch (Throwable t) {
            L.e("输入法广播注册失败: " + t);
        }
    }

    private void unregister() {
        if (registered && receiver != null) {
            try { unregisterReceiver(receiver); } catch (Throwable ignored) {}
        }
        registered = false;
        receiver = null;
    }

    /** 服务侧调用：把文本通过广播交给内置输入法上屏。 */
    public static void inputText(Context ctx, String text) {
        try {
            Intent i = new Intent(ACTION_INPUT).setPackage(ctx.getPackageName());
            i.putExtra(EXTRA_TEXT, text);
            ctx.sendBroadcast(i);
        } catch (Throwable t) {
            L.e("输入法文本广播失败: " + t);
        }
    }

    /** 清空当前输入框。 */
    public static void clearText(Context ctx) {
        try {
            ctx.sendBroadcast(new Intent(ACTION_CLEAR).setPackage(ctx.getPackageName()));
        } catch (Throwable ignored) {
        }
    }

    /** 本输入法是否已是当前输入法。 */
    public static boolean isCurrent(Context ctx) {
        try {
            InputMethodManager imm =
                    (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm == null) return false;
            String id = android.provider.Settings.Secure.getString(
                    ctx.getContentResolver(), android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            return id != null && id.contains(ctx.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }
}
