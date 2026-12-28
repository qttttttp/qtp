package com.htserver;

import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Window;
import android.view.WindowManager;

/** ht-server 面板，以弹窗形式铺在原主界面上（桌面右上角「ht-server」按钮点开它）。 */
public class PanelActivity extends MainActivity {

    @Override
    protected void onCreate(Bundle b) {
        try { requestWindowFeature(android.view.Window.FEATURE_NO_TITLE); } catch (Throwable ignored) {}
        super.onCreate(b);
        try {
            Window w = getWindow();
            DisplayMetrics dm = getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = (int) (dm.widthPixels * 0.94);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
        } catch (Throwable ignored) {}
    }
}
