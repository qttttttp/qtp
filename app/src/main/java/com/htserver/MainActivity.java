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

    /** 前台读到的剪贴板缓存：App 有窗口焦点时更新，供后台 HTTP 命令「收剪贴」读取。 */
    private static String sForeClip = null;

    /**
     * 供 CommandDispatcher.doGetClip 调用：只有 Activity 在前台且有窗口焦点时读系统剪贴板才不受
     * Android 10+ 后台限制。用 Service 的 context 读会被系统判为后台而返回 null/抛异常——
     * 这正是「App 明明在前台、剪贴板有内容，却读为空」的根因。
     * 有焦点时读成功会更新缓存；无焦点时回退最近一次成功读到的内容。
     */
    public static String readClipForeground() {
        MainActivity a = instance;
        // 注意：这里不再返回缓存。旧实现「无焦点就返回 sForeClip」会让调用方误以为读到了，
        // 从而跳过悬浮窗 / Service 通道，最终把上次发剪贴的旧内容当成电视当前剪贴板。
        if (a == null) return null;
        try {
            if (!a.hasWindowFocus()) {
                L.w("收剪贴：Activity 无窗口焦点，交给悬浮窗/Service 通道");
                return null;
            }
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                L.w("收剪贴：系统剪贴板无内容（hasPrimaryClip=false）");
                return null;
            }
            ClipData.Item item = cm.getPrimaryClip().getItemAt(0);
            if (item == null) return null;
            CharSequence cs = item.coerceToText(a);
            String s = cs == null ? null : cs.toString();
            if (s != null && s.length() > 0) {
                sForeClip = s;
                L.i("收剪贴：前台读系统剪贴板成功 " + s.length() + " 字");
                return s;
            }
        } catch (Throwable t) {
            L.w("收剪贴：前台读剪贴板异常: " + t);
        }
        return null;
    }

    /** 拿不到系统剪贴板时的最后兜底：发剪贴/前台读的缓存综合判断交给调用方，这里仅返回前台缓存。 */
    public static String foreClipCache() { return sForeClip; }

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

        // 7.5) 权限设置：直达本应用详情页，开启「后台弹出界面/自启动/关联启动」，
        //       解决 MIUI 等 ROM 拦截后台启动应用导致「应用开」无效的问题
        Button permBtn = mkBtn();
        permBtn.setText("权限设置（后台弹窗/自启动）");
        permBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openAppDetails(); }
        });
        root.addView(permBtn, rowFull());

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
            // 不再重启服务：截图授权只影响 CaptureManager 的进程内静态令牌，
            // 与 root/screencap 能力检测无关；重启会让 8765/8888 端口断开几秒，
            // 客户端正在轮询的预览请求全部失败，看起来像「点完授权就卡住」。
            if (resultCode == RESULT_OK) {
                // 授权成功 ≠ 一定能取到帧：安卓 9 没有无障碍截屏、screencap 又要 root，
                // MediaProjection 是唯一通道，必须真截一张才知道能不能用。
                toast("截屏授权成功，正在验证…");
                final Context app = getApplicationContext();
                new Thread(new Runnable() {
                    public void run() {
                        final String msg = CaptureManager.warmUp(app);
                        runOnUiThread(new Runnable() {
                            public void run() {
                                refresh();
                                Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                }).start();
            } else {
                toast("截屏授权被拒绝");
            }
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

    /** 编辑第三方发送 intent 的完整配置（接收端在客户端 Lua 里）。 */
    private void showExtImeDialog() {
        final EditText cfgEt = new EditText(this);
        cfgEt.setGravity(android.view.Gravity.TOP);
        cfgEt.setMinLines(10);
        cfgEt.setTextSize(12);
        cfgEt.setHint("每行一条，| 分隔");
        String saved = Prefs.extIntentCfg(this);
        if (saved == null || saved.trim().length() == 0) {
            // 兼容旧配置：把旧的 action/extra/前缀转成新格式
            String action = Prefs.extImeAction(this);
            String extra = Prefs.extImeExtra(this);
            String prefix = Prefs.extImePrefix(this);
            saved = "A|" + action + "\nE|s|" + extra + "|"
                    + (prefix == null ? "" : prefix) + "%TEXT%";
        }
        cfgEt.setText(saved);

        ScrollView sv = new ScrollView(this);
        sv.addView(cfgEt, new ScrollView.LayoutParams(-1, -2));

        new AlertDialog.Builder(this)
                .setTitle("第三方广播 Intent 配置")
                .setMessage("格式（每行一条，| 分隔，%TEXT%=本次文字）：\n"
                        + "A|action\nPKG|包名(可选)\nCAT|分类(可多行)\n"
                        + "FLAG|十进制flags(可选)\nDATA|uri(可选)\nTYPE|mime(可选)\n"
                        + "E|类型|key|值   （类型 s/i/l/b/f=字符串/整数/长整/布尔/浮点，可多行）\n"
                        + "例：E|s|text|a%TEXT% → 发送 text=a1")
                .setView(sv)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        Prefs.setExtIntentCfg(MainActivity.this,
                                cfgEt.getText().toString());
                        toast("广播配置已保存");
                    }
                })
                .setNeutralButton("恢复默认", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        Prefs.setExtIntentCfg(MainActivity.this, ExternalIme.DEFAULT_CFG);
                        toast("已恢复默认（Trime）");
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

        // 截图现在优先走本地 screencap（无需 MediaProjection 授权）：
        // 若 screencap 命令可用，直接显示「免授权」，避免用户反复点「截屏授权」。
        // 只有 screencap 不可用时才显示投影授权状态。
        boolean scReady = e != null && e.screencap;
        boolean proj = CaptureManager.authorized();
        if (scReady) captureBtn.setText("截屏 ✓免授权");
        else captureBtn.setText("截屏 " + (proj ? "✓已授权" : "✗点授权"));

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

    /**
     * 直达本应用的「应用信息」详情页。
     * 在这里开启「后台弹出界面 / 自启动 / 关联启动 / 无省电限制」，
     * 否则 MIUI/HyperOS 等 ROM 会静默拦截从后台服务发起的「应用开」，导致命令无效。
     */
    private void openAppDetails() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            toast("请开启：后台弹出界面 / 自启动 / 关联启动 / 省电无限制");
        } catch (Throwable t) {
            // 低版本或定制 ROM 无该 action 时，回退到应用管理列表
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS));
                toast("在列表中找到本 App 并开启后台弹窗/自启动");
            } catch (Throwable t2) {
                toast("无法打开应用设置：" + t2);
            }
        }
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
