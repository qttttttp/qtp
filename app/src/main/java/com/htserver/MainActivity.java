package com.htserver;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/** 主界面：状态 / 能力 / 端口 / 引擎模式 / 无障碍与截屏授权 / 日志。代码构建，不依赖资源 ID。 */
public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 9001;

    private TextView status;
    private TextView log;
    private EditText cmdPortEt;
    private EditText imgPortEt;
    private Button modeBtn;
    private TextView authTip;
    private final Handler handler = new Handler();

    private final Runnable tick = new Runnable() {
        public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("ht 服务端（兼容安卓 4.0 / 高版本免 root）");
        title.setTextSize(19);
        title.setTextColor(0xFF1565C0);
        root.addView(title, lp(-1, -2, 0, 0, 0, 10));

        TextView intro = new TextView(this);
        intro.setText("与手机端 main.lua 配套：命令端口 8765、图片端口 8888。\n"
                + "高版本可开无障碍服务免 root 实现遥控；root 设备全功能。建议允许自启动与后台运行。");
        intro.setTextSize(12);
        root.addView(intro, lp(-1, -2, 0, 0, 0, 8));

        status = new TextView(this);
        status.setTextSize(13);
        status.setTextIsSelectable(true);
        root.addView(status, lp(-1, -2, 0, 0, 0, 8));

        // 引擎模式
        modeBtn = new Button(this);
        modeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int m = (Prefs.mode(MainActivity.this) + 1) % 3;
                Prefs.setMode(MainActivity.this, m);
                applyMode();
                toast("引擎模式：" + modeName(m));
                refresh();
            }
        });
        root.addView(modeBtn, lp(-1, -2, 0, 0, 0, 6));

        // 授权区
        LinearLayout auth = new LinearLayout(this);
        auth.setOrientation(LinearLayout.HORIZONTAL);
        Button a11yBtn = new Button(this);
        a11yBtn.setText("开启无障碍服务");
        a11yBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openAccessibility();
            }
        });
        Button captureBtn = new Button(this);
        captureBtn.setText("截屏授权");
        captureBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (android.os.Build.VERSION.SDK_INT < 21) {
                    toast("截图授权需安卓 5.0+");
                    return;
                }
                CaptureManager.requestPermission(MainActivity.this, REQ_CAPTURE);
            }
        });
        auth.addView(a11yBtn, new LinearLayout.LayoutParams(0, -2, 1));
        auth.addView(captureBtn, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(auth, lp(-1, -2, 0, 0, 0, 4));

        // 输入法设置：把内置「ht遥控输入法」设为当前输入法，数字键即可用 InputConnection 上屏
        Button imeBtn = new Button(this);
        imeBtn.setText("输入法设置（数字键用）");
        imeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    toast("在输入法列表里启用「ht遥控输入法」并设为当前输入法");
                } catch (Exception e) {
                    toast("无法打开输入法设置");
                }
            }
        });
        root.addView(imeBtn, lp(-1, -2, 0, 0, 0, 4));

        authTip = new TextView(this);
        authTip.setTextSize(11);
        root.addView(authTip, lp(-1, -2, 0, 0, 0, 8));

        // 端口
        LinearLayout ports = new LinearLayout(this);
        ports.setOrientation(LinearLayout.HORIZONTAL);
        cmdPortEt = new EditText(this);
        cmdPortEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        cmdPortEt.setHint("命令端口");
        cmdPortEt.setText(String.valueOf(Prefs.cmdPort(this)));
        imgPortEt = new EditText(this);
        imgPortEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        imgPortEt.setHint("图片端口");
        imgPortEt.setText(String.valueOf(Prefs.imgPort(this)));
        ports.addView(cmdPortEt, new LinearLayout.LayoutParams(0, -2, 1));
        ports.addView(imgPortEt, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(ports, lp(-1, -2, 0, 0, 0, 8));

        Button save = new Button(this);
        save.setText("保存端口并重启");
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    int cp = Integer.parseInt(cmdPortEt.getText().toString().trim());
                    int ip = Integer.parseInt(imgPortEt.getText().toString().trim());
                    if (cp < 1 || cp > 65535 || ip < 1 || ip > 65535) throw new NumberFormatException();
                    Prefs.setPorts(MainActivity.this, cp, ip);
                    if (HtService.instance != null) HtService.instance.restartServers();
                    else HtService.start(MainActivity.this);
                    toast("端口已保存");
                } catch (Exception e) {
                    toast("端口号无效（1-65535）");
                }
            }
        });
        root.addView(save, lp(-1, -2, 0, 0, 0, 6));

        LinearLayout ops = new LinearLayout(this);
        ops.setOrientation(LinearLayout.HORIZONTAL);
        Button detect = new Button(this);
        detect.setText("重新检测");
        detect.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { restartWithDetect(); }
        });
        Button restart = new Button(this);
        restart.setText("重启服务");
        restart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                stopService(new Intent(MainActivity.this, HtService.class));
                HtService.start(MainActivity.this);
            }
        });
        Button stop = new Button(this);
        stop.setText("停止服务");
        stop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                stopService(new Intent(MainActivity.this, HtService.class));
            }
        });
        ops.addView(detect, new LinearLayout.LayoutParams(0, -2, 1));
        ops.addView(restart, new LinearLayout.LayoutParams(0, -2, 1));
        ops.addView(stop, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(ops, lp(-1, -2, 0, 0, 0, 8));

        // 日志标题 + 复制 / 清除按钮
        LinearLayout logBar = new LinearLayout(this);
        logBar.setOrientation(LinearLayout.HORIZONTAL);
        logBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView logTitle = new TextView(this);
        logTitle.setText("运行日志：");
        logTitle.setTextSize(13);
        logBar.addView(logTitle, new LinearLayout.LayoutParams(0, -2, 1));

        Button copyLogBtn = new Button(this);
        copyLogBtn.setText("复制日志");
        copyLogBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { copyLogs(); }
        });
        Button clearLogBtn = new Button(this);
        clearLogBtn.setText("清除日志");
        clearLogBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                L.clear();
                refresh();
                toast("日志已清除");
            }
        });
        logBar.addView(copyLogBtn, new LinearLayout.LayoutParams(-2, -2));
        logBar.addView(clearLogBtn, new LinearLayout.LayoutParams(-2, -2));
        root.addView(logBar, lp(-1, -2, 0, 0, 0, 4));

        log = new TextView(this);
        log.setTextSize(11);
        log.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(log, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        applyMode();
        HtService.start(this);
        refresh();
        handler.postDelayed(tick, 1000);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CAPTURE) {
            CaptureManager.onActivityResult(this, resultCode, data);
            restartWithDetect();
            toast(resultCode == RESULT_OK ? "截屏授权成功" : "截屏授权被拒绝");
        }
    }

    private void restartWithDetect() {
        Shell.resetRootCache();
        stopService(new Intent(this, HtService.class));
        HtService.start(this);
    }

    private void applyMode() {
        modeBtn.setText("引擎模式：" + modeName(Prefs.mode(this)) + "（点击切换）");
    }

    private static String modeName(int m) {
        return m == 1 ? "仅 root" : (m == 2 ? "仅无障碍" : "自动");
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyMode();
        refresh();
    }

    private void refresh() {
        HtService s = HtService.instance;
        StringBuilder b = new StringBuilder();
        b.append("服务状态：").append(s != null ? "运行中" : "未运行").append('\n');
        b.append("引擎模式：").append(modeName(Prefs.mode(this))).append('\n');
        b.append("本机 IP：").append(localIp()).append('\n');
        b.append("端口：命令 ").append(Prefs.cmdPort(this))
         .append(" / 图片 ").append(Prefs.imgPort(this)).append('\n');
        b.append("数字键输入法：").append(HtIme.isCurrent(this) ? "已设为当前输入法" : "未设为当前（点上方按钮设置）").append('\n');
        if (s != null && s.env != null) {
            RootEnv e = s.env;
            b.append("root：").append(yes(e.root)).append("    ")
             .append("无障碍(系统)：").append(yes(e.a11y)).append("    ")
             .append("截屏授权：").append(yes(e.projection)).append('\n');
            if (e.a11y && !e.a11yConnected) {
                b.append("  ↳ 系统已勾选，但服务未连接（重启设备或重装后首次需重新打开一次）\n");
            }
            b.append("按键：").append(yes(e.canKey() || e.a11y)).append("   ")
             .append("点击：").append(yes(e.canTap() || e.a11y)).append("   ")
             .append("滑动：").append(yes(e.canSwipe() || e.a11y)).append('\n');
            b.append("截图：").append(yes(e.canScreenshot() || e.projection)).append("   ")
             .append("触摸设备：").append(e.touchDevice == null ? "未找到" : e.touchDevice).append('\n');
        }
        status.setText(b.toString());

        boolean needA11y = Prefs.mode(this) != 1;
        if (!needA11y) authTip.setText("当前为仅 root 模式，无需无障碍/截屏授权");
        else {
            RootEnv e = s != null ? s.env : null;
            boolean a = e != null && e.a11y;
            boolean p = e != null && e.projection;
            authTip.setText("无障碍：" + (a ? "已开启" : "未开启→点「开启无障碍服务」")
                    + "\n截屏：" + (p ? "已授权" : "未授权→点「截屏授权」并允许"));
        }
        log.setText(L.snapshot());
    }

    private static String yes(boolean v) { return v ? "可用" : "不可用"; }

    private String localIp() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return "未知";
            int i = wm.getConnectionInfo().getIpAddress();
            if (i == 0) return "未连 WiFi";
            return String.format(Locale.US, "%d.%d.%d.%d",
                    i & 0xff, (i >> 8) & 0xff, (i >> 16) & 0xff, (i >> 24) & 0xff);
        } catch (Exception e) {
            return "未知";
        }
    }

    /**
     * 开启无障碍服务：
     * - 有 root：直接写入系统启用列表（免在列表里翻找）
     * - 无 root：直达本服务的详情页（API 24+），低版本回退到无障碍总列表
     */
    private void openAccessibility() {
        final boolean root = Shell.hasRoot();
        if (root && HtAccessibility.enableByRoot(this)) {
            toast("已用 root 开启无障碍，正在刷新状态");
            restartWithDetect();
            handler.postDelayed(new Runnable() {
                public void run() { refresh(); }
            }, 1200);
            return;
        }
        // 无 root 或 root 写入失败：直达本服务详情页
        boolean opened = false;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                Intent i = new Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS");
                i.setData(Uri.parse("package:" + getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                opened = true;
            }
        } catch (Exception ignored) {}
        if (!opened) {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                opened = true;
            } catch (Exception ignored) {}
        }
        toast(opened ? "请开启「ht 服务端无障碍」" : "无法打开无障碍设置");
    }

    /** 复制运行日志到剪贴板（兼容 API 11+）。 */
    private void copyLogs() {
        String text = L.snapshot();
        if (text == null || text.length() == 0) {
            toast("日志为空");
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("ht服务端日志", text));
            toast("日志已复制到剪贴板");
        } catch (Throwable t) {
            toast("复制失败：" + t);
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private LinearLayout.LayoutParams lp(int w, int h, int ml, int mt, int mr, int mb) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(ml, mt, mr, mb);
        return p;
    }
}
