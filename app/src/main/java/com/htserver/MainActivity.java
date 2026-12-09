package com.htserver;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** 主界面：全部为统一尺寸的按钮网格，状态直接显示在按钮上，无冗余提示区。 */
public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 9001;
    public static MainActivity instance;

    private TextView log;
    private EditText cmdPortEt;
    private EditText imgPortEt;
    private Button modeBtn;
    private Button a11yBtn;
    private Button captureBtn;
    private Button projectionBtn;
    private Button imeBtn;
    private Button channelBtn;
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
        instance = this;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        // 1) 引擎模式（整行）
        modeBtn = mkBtn();
        modeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int m = (Prefs.mode(MainActivity.this) + 1) % 3;
                Prefs.setMode(MainActivity.this, m);
                toast("引擎模式：" + modeName(m));
                refresh();
            }
        });
        root.addView(modeBtn, rowFull());

        // 2) 授权区：无障碍 / 截屏授权 / 投影模式（三等分）
        LinearLayout auth = row();
        a11yBtn = mkBtn();
        a11yBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openAccessibility(); }
        });
        captureBtn = mkBtn();
        captureBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (android.os.Build.VERSION.SDK_INT < 21) {
                    toast("截图授权需安卓 5.0+");
                    return;
                }
                CaptureManager.requestPermission(MainActivity.this, REQ_CAPTURE);
            }
        });
        projectionBtn = mkBtn();
        projectionBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int m = (Prefs.projectionMode(MainActivity.this) + 1) % 2;
                Prefs.setProjectionMode(MainActivity.this, m);
                CaptureManager.onModeChanged(MainActivity.this);
                refresh();
                toast("截图模式：" + projectionName(m) + (m == 0 ? "（通知常驻，截图稳）" : "（通知闪现，需重新授权）"));
            }
        });
        auth.addView(a11yBtn, cell());
        auth.addView(captureBtn, cell());
        auth.addView(projectionBtn, cell());
        root.addView(auth, rowFull());

        // 3) 输入法 / 输入通道（两等分）
        LinearLayout imeRow = row();
        imeBtn = mkBtn();
        imeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    toast("启用「ht遥控输入法」或第三方输入法（如 Trime）");
                } catch (Exception e) {
                    toast("无法打开输入法设置");
                }
            }
        });
        channelBtn = mkBtn();
        channelBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int c = (Prefs.inputChannel(MainActivity.this) + 1) % 3;
                Prefs.setInputChannel(MainActivity.this, c);
                refresh();
                toast("输入通道：" + channelName(c));
            }
        });
        imeRow.addView(imeBtn, cell());
        imeRow.addView(channelBtn, cell());
        root.addView(imeRow, rowFull());

        // 4) 编辑广播协议（整行）
        Button extImeBtn = mkBtn();
        extImeBtn.setText("编辑第三方广播协议（Trime 等）");
        extImeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showExtImeDialog(); }
        });
        root.addView(extImeBtn, rowFull());

        // 5) 端口（两等分）
        LinearLayout ports = row();
        cmdPortEt = new EditText(this);
        cmdPortEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        cmdPortEt.setHint("命令端口");
        cmdPortEt.setGravity(Gravity.CENTER);
        cmdPortEt.setTextSize(14);
        cmdPortEt.setText(String.valueOf(Prefs.cmdPort(this)));
        imgPortEt = new EditText(this);
        imgPortEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        imgPortEt.setHint("图片端口");
        imgPortEt.setGravity(Gravity.CENTER);
        imgPortEt.setTextSize(14);
        imgPortEt.setText(String.valueOf(Prefs.imgPort(this)));
        ports.addView(cmdPortEt, cell());
        ports.addView(imgPortEt, cell());
        root.addView(ports, rowFull());

        // 6) 保存端口（整行）
        Button save = mkBtn();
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
        root.addView(save, rowFull());

        // 7) 运维：重新检测 / 重启服务 / 停止服务（三等分）
        LinearLayout ops = row();
        Button detect = mkBtn();
        detect.setText("重新检测");
        detect.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { restartWithDetect(); }
        });
        Button restart = mkBtn();
        restart.setText("重启服务");
        restart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                stopService(new Intent(MainActivity.this, HtService.class));
                HtService.start(MainActivity.this);
            }
        });
        Button stop = mkBtn();
        stop.setText("停止服务");
        stop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                stopService(new Intent(MainActivity.this, HtService.class));
                refresh();
            }
        });
        ops.addView(detect, cell());
        ops.addView(restart, cell());
        ops.addView(stop, cell());
        root.addView(ops, rowFull());

        // 8) 日志按钮：复制 / 清除（两等分）
        LinearLayout logBar = row();
        Button copyLogBtn = mkBtn();
        copyLogBtn.setText("复制日志");
        copyLogBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { copyLogs(); }
        });
        Button clearLogBtn = mkBtn();
        clearLogBtn.setText("清除日志");
        clearLogBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                L.clear();
                refresh();
                toast("日志已清除");
            }
        });
        logBar.addView(copyLogBtn, cell());
        logBar.addView(clearLogBtn, cell());
        root.addView(logBar, rowFull());

        // 9) 日志区（占满剩余高度）
        log = new TextView(this);
        log.setTextSize(11);
        log.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(log, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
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

    private static String modeName(int m) {
        return m == 1 ? "仅 root" : (m == 2 ? "仅无障碍" : "自动");
    }

    private static String projectionName(int m) {
        return m == 1 ? "截完即停" : "会话保活";
    }

    private static String channelName(int c) {
        return c == 1 ? "第三方广播" : (c == 2 ? "内置+广播" : "内置输入法");
    }

    private static String channelShort(int c) {
        return c == 1 ? "广播" : (c == 2 ? "双通道" : "内置");
    }

    /** 编辑第三方发送 intent 的协议（接收端在客户端 Lua 里）。 */
    private void showExtImeDialog() {
        final EditText actionEt = new EditText(this);
        actionEt.setHint("action");
        actionEt.setText(Prefs.extImeAction(this));
        final EditText extraEt = new EditText(this);
        extraEt.setHint("extra 键名");
        extraEt.setText(Prefs.extImeExtra(this));
        final EditText prefixEt = new EditText(this);
        prefixEt.setHint("文字前缀（可空）");
        prefixEt.setText(Prefs.extImePrefix(this));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(6);
        box.setPadding(p, p, p, p);
        box.addView(actionEt, lp(-1, -2, 0, 0, 0, 4));
        box.addView(extraEt, lp(-1, -2, 0, 0, 0, 4));
        box.addView(prefixEt, lp(-1, -2, 0, 0, 0, 4));

        new AlertDialog.Builder(this)
                .setTitle("第三方输入广播协议")
                .setMessage("发送值 = 前缀 + 文字。例：action=com.osfans.trime.Commit_tasker，extra=text，前缀=a → 发送 text=a1")
                .setView(box)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        Prefs.setExtIme(MainActivity.this,
                                actionEt.getText().toString().trim(),
                                extraEt.getText().toString().trim(),
                                prefixEt.getText().toString());
                        toast("广播协议已保存");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    /** 把所有状态刷新到对应按钮上（无独立状态文本区）。 */
    private void refresh() {
        HtService s = HtService.instance;
        RootEnv e = s != null ? s.env : null;

        modeBtn.setText("引擎：" + modeName(Prefs.mode(this))
                + (e != null && e.root ? " · root" : " · 无root"));

        boolean a11y = e != null && e.a11y;
        a11yBtn.setText("无障碍 " + (a11y ? "✓已开启" : "✗点开启"));

        boolean proj = e != null && e.projection;
        captureBtn.setText("截屏 " + (proj ? "✓已授权" : "✗点授权"));

        projectionBtn.setText("投影 " + projectionName(Prefs.projectionMode(this)));

        imeBtn.setText("输入法 " + (HtIme.isCurrent(this) ? "✓当前" : "点设置"));

        channelBtn.setText("通道 " + channelShort(Prefs.inputChannel(this)));

        log.setText(L.snapshot());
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

    private Button mkBtn() {
        Button b = new Button(this);
        b.setTextSize(12.5f);
        b.setMinimumHeight(dp(42));
        return b;
    }

    /** 一行容器在父布局中的参数：满宽、固定高度、统一下边距。 */
    private LinearLayout.LayoutParams rowFull() {
        return lp(-1, dp(44), 0, 0, 0, dp(6));
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    /** 子控件在一行内等分宽、占满行高。 */
    private LinearLayout.LayoutParams cell() {
        return new LinearLayout.LayoutParams(0, -1, 1);
    }

    private LinearLayout.LayoutParams lp(int w, int h, int ml, int mt, int mr, int mb) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(ml, mt, mr, mb);
        return p;
    }
}
