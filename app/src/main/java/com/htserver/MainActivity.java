package com.htserver;

import android.app.Activity;
import android.graphics.drawable.StateListDrawable;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
    private static final int REQ_STORAGE = 9002;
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

    /**
     * v89: 本应用输入框的写操作必须在主线程执行 —— ~输入~ / ~设输入~ 的调用发生在 HTTP 工作线程，
     * 在 Android 17（api 37）上从工作线程直接改 EditText 会导致界面卡死（跨线程访问 View）。
     * 这里在没有主线程 Looper 的线程里 post 到主线程执行，最多等 1.5 秒后在调用线程取回结果。
     */
    private static String runOnUiLocked(final EditText et, final String text, final boolean append) {
        final String[] holder = new String[1];
        Runnable task = new Runnable() {
            public void run() {
                try {
                    if (append) {
                        int s = Math.max(0, Math.min(et.getSelectionStart(), et.getText().length()));
                        et.getText().insert(s, text);
                        holder[0] = "OK(本应用输入框追加 " + text.length() + " 字)";
                    } else {
                        et.setText(text);
                        et.setSelection(text.length());
                        holder[0] = "OK(本应用输入框设为 " + text.length() + " 字)";
                    }
                } catch (Throwable ignored) {}
            }
        };
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                task.run();
                return holder[0];
            }
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            et.post(new Runnable() {
                public void run() {
                    task.run();
                    latch.countDown();
                }
            });
            latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS);
            return holder[0];
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 本应用在前台、且有聚焦的输入框时，把文本直接写进该输入框（本进程内操作，不需要任何权限）。 */
    public static String appendOwnInput(String text) {
        EditText et = ownFocusedEdit();
        if (et == null) return null;
        return runOnUiLocked(et, text == null ? "" : text, true);
    }

    public static String setOwnInput(String text) {
        EditText et = ownFocusedEdit();
        if (et == null) return null;
        return runOnUiLocked(et, text == null ? "" : text, false);
    }

    private static EditText ownFocusedEdit() {
        MainActivity a = instance;
        if (a != null && !a.isFinishing()) {
            try {
                if (a.hasWindowFocus()) {
                    View v = a.getCurrentFocus();
                    if (v instanceof EditText) return (EditText) v;
                }
            } catch (Throwable ignored) {}
        }
        // v121: MainActivity 自己的 AlertDialog 输入框（广播协议配置、投屏名称、开机脚本等），
        // 弹窗是独立 Window，getCurrentFocus() 看不到里面的 EditText，由 DialogRemote 登记。
        try {
            EditText de = DialogRemote.activeEdit;
            if (de != null && de.isShown() && de.getWindowToken() != null
                    && (de.hasWindowFocus() || de.isFocused())) {
                return de;
            }
        } catch (Throwable ignored) {}
        // v86b: 桌面模式（LauncherActivity 的 AlertDialog 输入框）—— 之前只看 MainActivity.instance，
        // 桌面弹窗里的输入框写了也返回 null，于是掉到 root 的 input text 分支（中文输不进去）。
        try {
            EditText le = LauncherActivity.activeEdit;
            if (le != null && le.isShown() && le.getWindowToken() != null
                    && (le.hasWindowFocus() || le.isFocused())) {
                return le;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private TextView log;
    private ScrollView logSv;
    private String lastLogText = "";
    private EditText cmdPortEt;
    private EditText imgPortEt;
    private Button modeBtn;
    private Button a11yBtn;
    private Button captureBtn;
    private Button imeBtn;
    private Button channelBtn;
    private Button dlnaBtn;
    private Button chargeBtn;
    private Button chargeOffBtn;
    private Button deskModeBtn;
    private final Handler handler = new Handler();

    /** 本次进程是否已经自动弹过截屏授权框：避免每次回到界面都弹一次骚扰。 */
    private static boolean autoAskDone = false;
    private int autoAskTries = 0;

    private final Runnable tick = new Runnable() {
        public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    /**
     * 打开 App 时自动申请一次截屏授权。
     * 只在「确实没有别的截图通道」时才弹：
     *   - 已有 MediaProjection 令牌 → 不弹
     *   - screencap 可用（root / shell）→ 不弹
     *   - 无障碍截图可用（Android 11+ 且服务已连接）→ 不弹
     * 否则安卓 9 这类设备没有任何截图通道，必须用户点一次授权，所以主动弹，省得用户找按钮。
     */
    private final Runnable autoAsk = new Runnable() {
        public void run() {
            if (autoAskDone) return;
            HtService s = HtService.instance;
            RootEnv e = s == null ? null : s.env;
            if (e == null && autoAskTries++ < 30) {  // 能力检测在后台线程，最多等约 12 秒
                handler.postDelayed(this, 400);
                return;
            }
            autoAskDone = true;
            if (CaptureManager.authorized()) return;
            if (e != null && e.screencap) return;
            if (HtAccessibility.canShot()) return;
            // Android 11+ 且无障碍已勾选：无障碍截图迟早可用，不必占用投影通知
            if (e != null && e.a11y && android.os.Build.VERSION.SDK_INT >= 30) return;
            L.i("自动申请截屏授权（当前无其他可用截图通道）");
            requestCapture(true);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        Prefs.setUserStopped(this, false);

        // v44: 横屏时把日志移到右侧（左侧按钮列 + 右侧日志两栏）
        boolean land = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout outer = land ? new LinearLayout(this) : null;
        if (outer != null) outer.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(8);
        root.setPadding(pad, pad, pad, pad);

        // 1) 状态与授权：引擎 / 无障碍 / 截屏（每行三个按钮）
        LinearLayout auth = row();
        modeBtn = mkBtn();
        modeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int m = (Prefs.mode(MainActivity.this) + 1) % 3;
                Prefs.setMode(MainActivity.this, m);
                toast("引擎模式：" + modeName(m));
                refresh();
            }
        });
        a11yBtn = mkBtn();
        a11yBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openAccessibility(); }
        });
        captureBtn = mkBtn();
        captureBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { requestCapture(false); }
        });
        auth.addView(modeBtn, cell());
        auth.addView(a11yBtn, cell());
        auth.addView(captureBtn, cell());
        root.addView(auth, rowFull());

        // 2) 输入：输入法 / 通道 / 广播协议
        LinearLayout imeRow = row();
        imeBtn = mkBtn();
        imeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    toast("启用「ht遥控输入法」或第三方输入法（中文兔 / ok影视）");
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
        Button extImeBtn = mkBtn();
        extImeBtn.setText("广播 输入法/播放器");
        extImeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showExtImeDialog(); }
        });
        imeRow.addView(imeBtn, cell());
        imeRow.addView(channelBtn, cell());
        imeRow.addView(extImeBtn, cell());
        root.addView(imeRow, rowFull());

        // 3) 投屏 / 投屏名称 / 拔电关机（菜单：拔电关机、插电开机、恢复）
        LinearLayout dlnaRow = row();
        dlnaBtn = mkBtn();
        dlnaBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean nv = !Prefs.dlnaEnabled(MainActivity.this);
                Prefs.setDlnaEnabled(MainActivity.this, nv);
                HtService svc = HtService.get();
                if (svc != null) svc.restartDlna();
                refresh();
                toast(nv ? "投屏接收已开启" : "投屏接收已关闭");
            }
        });
        Button dlnaNameBtn = mkBtn();
        dlnaNameBtn.setText("投屏名称");
        dlnaNameBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showDlnaNameDialog(); }
        });
        chargeOffBtn = mkBtn();
        chargeOffBtn.setText("拔电关机");
        chargeOffBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showChargeMenu(); }
        });
        dlnaRow.addView(dlnaBtn, cell());
        dlnaRow.addView(dlnaNameBtn, cell());
        dlnaRow.addView(chargeOffBtn, cell());
        root.addView(dlnaRow, rowFull());

        // 4) 桌面模式 / 设为系统桌面 / 下载 ht遥控（二维码）
        LinearLayout deskRow = row();
        deskModeBtn = mkBtn();
        deskModeBtn.setText("启动桌面模式");
        deskModeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (LauncherActivity.isAlive()) {
                    LauncherActivity.closeDesk();
                    toast("已关闭桌面模式");
                    refresh();
                    return;
                }
                try {
                    startActivity(new Intent(MainActivity.this, LauncherActivity.class));
                } catch (Throwable t) {
                    toast("无法启动桌面模式：" + t);
                }
            }
        });
        Button setHomeBtn = mkBtn();
        setHomeBtn.setText("设置成系统桌面");
        setHomeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openHomeSettings(); }
        });
        Button qrBtn = mkBtn();
        qrBtn.setText("下载 ht遥控");
        qrBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showHtRemoteQr(); }
        });
        deskRow.addView(deskModeBtn, cell());
        deskRow.addView(setHomeBtn, cell());
        deskRow.addView(qrBtn, cell());
        root.addView(deskRow, rowFull());

        // 5) 权限 / 复制日志 / 清除日志
        LinearLayout bottom = row();
        Button permBtn = mkBtn();
        permBtn.setText("权限/自启动");
        permBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showPermMenu(); }
        });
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
        bottom.addView(permBtn, cell());
        bottom.addView(copyLogBtn, cell());
        bottom.addView(clearLogBtn, cell());
        root.addView(bottom, rowFull());

        // 6) 运维：重新检测 / 重启服务 / 停止服务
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

        // 7) 端口：端口输入框 + 保存端口（保存端口放在最后）
        LinearLayout ports = row();
        cmdPortEt = new EditText(this);
        cmdPortEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        cmdPortEt.setHint("命令端口");
        cmdPortEt.setGravity(Gravity.CENTER);
        cmdPortEt.setTextSize(13);
        cmdPortEt.setText(String.valueOf(Prefs.cmdPort(this)));
        Button save = mkBtn();
        save.setText("保存端口");
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    int cp = Integer.parseInt(cmdPortEt.getText().toString().trim());
                    if (cp < 1 || cp > 65535) throw new NumberFormatException();
                    Prefs.setPorts(MainActivity.this, cp, cp);
                    if (HtService.instance != null) HtService.instance.restartServers();
                    else HtService.start(MainActivity.this);
                    toast("端口已保存：命令与图片共用 " + cp);
                } catch (Exception e) {
                    toast("端口号无效（1-65535）");
                }
            }
        });
        ports.addView(cmdPortEt, cell());
        ports.addView(new View(this), cell());
        ports.addView(save, cell());
        root.addView(ports, rowFull());

        // 6) 日志区（占满剩余高度）
        log = new TextView(this);
        log.setTextSize(11);
        // v82: 日志区不抢焦点 —— setTextIsSelectable 会把 TextView 变成可聚焦/可点击，
        // 遥控器方向键就会被日志抢走，这里改为只读不可聚焦，滚动由 logSv 自己处理。
        log.setTextIsSelectable(false);
        log.setFocusable(false);
        log.setFocusableInTouchMode(false);
        log.setClickable(false);
        log.setLongClickable(false);
        log.setMovementMethod(null);
        logSv = new ScrollView(this);
        logSv.setFocusable(false);
        logSv.setFocusableInTouchMode(false);
        logSv.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        logSv.addView(log, new ScrollView.LayoutParams(-1, -2));
        if (land) {
            int colH = (int) (getResources().getDisplayMetrics().heightPixels * 0.82f);
            outer.addView(root, new LinearLayout.LayoutParams(0, colH, 56f));
            outer.addView(logSv, new LinearLayout.LayoutParams(0, colH, 44f));
            setContentView(outer);
        } else {
            root.addView(logSv, new LinearLayout.LayoutParams(-1, 0, 1));
            setContentView(root);
        }
        // v82: 根容器不再设为可聚焦，避免焦点被 root 抢走（按钮自己 focusableInTouchMode 即可）。
        root.setFocusable(false);
        root.setFocusableInTouchMode(false);
        // 焦点放到第一个按钮（放在 root/布局上方向键可能不响应）
        try {
            if (modeBtn != null) modeBtn.requestFocus();
            else root.requestFocus();
        } catch (Throwable ignored) {}
        // v82: 布局完成后若焦点不在按钮上，强制拉回第一个按钮
        root.post(new Runnable() { public void run() {
            try {
                if (modeBtn != null) {
                    View f = getCurrentFocus();
                    if (!(f instanceof Button)) modeBtn.requestFocus();
                }
            } catch (Throwable ignored) {}
        }});
        // 保持屏幕常亮：日志里出现过「front app goes to D screen off」后立刻被 hibernation
        // 判为不可见并 doze，导致端口被 close sockets。App 在前台期间不让屏幕熄灭，
        // 既避开这条链路，也方便用户在电视上盯日志。
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        HtService.start(this);
        refresh();
        handler.postDelayed(tick, 1000);
    }

    /**
     * 遥控器方向键在按钮间切焦点。
     *
     * <p>原因：手机处于触摸模式（touch mode）时，Android 不给 Button 焦点，
     * 物理遥控器的上下左右/确认按下去全无响应。
     * 这里不依赖系统的焦点查找，直接按按钮屏幕坐标找
     * 指定方向最近的一个，确认键直接触发当前按钮的 click。
     * 输入框（EditText）有焦点时不拦截，保留光标移动。
     */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        int kc = e.getKeyCode();
        // v121: 弹窗显示时把遥控按键（含返回键）转发给弹窗窗口，
        // 不再用主界面 moveFocusByKey 操作背后的按钮，也不会被 BACK 退出 Activity
        if (DialogRemote.isShowing()) {
            if (kc == android.view.KeyEvent.KEYCODE_BACK
                    || kc == android.view.KeyEvent.KEYCODE_DPAD_UP
                    || kc == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                    || kc == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                    || kc == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                    || kc == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                    || kc == android.view.KeyEvent.KEYCODE_ENTER) {
                if (DialogRemote.forwardKey(kc, e)) return true;
            }
        }
        boolean isDpad = kc == android.view.KeyEvent.KEYCODE_DPAD_UP
                || kc == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                || kc == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                || kc == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                || kc == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                || kc == android.view.KeyEvent.KEYCODE_ENTER;
        if (!isDpad) return super.dispatchKeyEvent(e);
        if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            // v82: 输入框只在左右/确认时放行；上下键可把焦点移回按钮区
            View cf0 = getCurrentFocus();
            if (cf0 instanceof EditText) {
                if (kc == android.view.KeyEvent.KEYCODE_DPAD_UP
                        || kc == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                    try { if (moveFocusByKey(kc)) return true; } catch (Throwable ignored) {}
                }
                return super.dispatchKeyEvent(e);
            }
            try {
                if (moveFocusByKey(kc)) return true;
            } catch (Throwable ignored) {}
        }
        return super.dispatchKeyEvent(e);
    }

    /** 按几何方向找最近的按钮并移焦点；确认键=click。 */
    private boolean moveFocusByKey(int kc) {
        java.util.List<Button> vis = new java.util.ArrayList<Button>();
        for (Button b : navBtns) {
            if (b != null && b.getVisibility() == View.VISIBLE && b.getWidth() > 0
                    && b.isShown()) vis.add(b);
        }
        if (vis.size() == 0) return false;
        View cf = getCurrentFocus();
        if (kc == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                || kc == android.view.KeyEvent.KEYCODE_ENTER) {
            for (Button b : vis) {
                if (b == cf) { b.performClick(); return true; }
            }
            vis.get(0).requestFocus();
            return true;
        }
        // v82: 当前焦点中心直接取 getCurrentFocus() 的实际坐标（焦点可能不在按钮上，
        // 例如落在日志区、根容器、EditText 上时，之前的 wi=0 默认值会把方向键吞掉）。
        int ccx = -1, ccy = -1;
        if (cf != null && cf.getWidth() > 0 && cf.getHeight() > 0) {
            int[] cl = new int[2];
            cf.getLocationOnScreen(cl);
            ccx = cl[0] + cf.getWidth() / 2;
            ccy = cl[1] + cf.getHeight() / 2;
        }
        if (ccx < 0) {
            vis.get(0).requestFocus();
            return true;
        }
        int best = -1;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < vis.size(); i++) {
            Button b = vis.get(i);
            if (b == cf) continue;
            int[] l = new int[2]; b.getLocationOnScreen(l);
            int bx = l[0] + b.getWidth() / 2;
            int by = l[1] + b.getHeight() / 2;
            int dx = bx - ccx, dy = by - ccy;
            boolean ok = false;
            double primary = 0, secondary = 0;
            if (kc == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) {
                ok = dx > 20 && Math.abs(dy) < Math.abs(dx) * 2;
                primary = dx; secondary = Math.abs(dy);
            } else if (kc == android.view.KeyEvent.KEYCODE_DPAD_LEFT) {
                ok = dx < -20 && Math.abs(dy) < Math.abs(dx) * 2;
                primary = -dx; secondary = Math.abs(dy);
            } else if (kc == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                ok = dy > 15 && Math.abs(dx) < Math.abs(dy) * 3;
                primary = dy; secondary = Math.abs(dx);
            } else if (kc == android.view.KeyEvent.KEYCODE_DPAD_UP) {
                ok = dy < -15 && Math.abs(dx) < Math.abs(dy) * 3;
                primary = -dy; secondary = Math.abs(dx);
            }
            if (!ok) continue;
            double score = primary + secondary * 0.5;
            if (score < bestScore) { bestScore = score; best = i; }
        }
        if (best < 0) return true; // 边界到了，吾不动焦点
        vis.get(best).requestFocus();
        return true;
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
                // v100: 去掉截屏验证过程的提示（预热验证仍执行，仅不再弹 toast）
                final Context app = getApplicationContext();
                new Thread(new Runnable() {
                    public void run() {
                        final String msg = CaptureManager.warmUp(app);
                        runOnUiThread(new Runnable() {
                            public void run() {
                                // v100: 去掉截屏可用提示，仅刷新状态
                                refresh();
                            }
                        });
                    }
                }).start();
            } else {
                // 用户这次没给：本进程内不再自动弹，避免反复骚扰；需要时点「截屏 点授权」重试
                autoAskDone = true;
                toast("已取消截屏授权（可点「截屏 点授权」重试）");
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

    private static String channelName(int c) {
        return c == 1 ? "第三方广播" : (c == 2 ? "内置+广播" : "内置输入法");
    }

    private static String channelShort(int c) {
        return c == 1 ? "广播" : (c == 2 ? "双通道" : "内置");
    }

    /** 编辑分类广播 Intent 配置：输入法 / 播放器两分类，含预设按钮一键填入、可改后保存。 */
    private void showExtImeDialog() {
        // v81: 广播弹窗按钮换行 + 加宽加高
        final boolean dlgLand = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        final int[] cat = {0};   // 0=输入法 1=播放器
        final android.widget.LinearLayout root = new android.widget.LinearLayout(this);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pd = dp(8);
        root.setPadding(pd, pd, pd, pd);

        // 分类切换按钮
        final Button catBtn = new Button(this);
        catBtn.setSingleLine(false);
        catBtn.setMaxLines(2);
        catBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        final EditText cfgEt = new EditText(this);
        cfgEt.setGravity(android.view.Gravity.TOP);
        cfgEt.setMinLines(8);
        cfgEt.setTextSize(12);
        cfgEt.setHint("每行一条，| 分隔，%TEXT% 占位");

        final android.widget.LinearLayout presetRow = row();

        // 剪贴板视频链接自动播放开关（仅播放器分类相关，但常驻便于找到）
        final Button autoPlayBtn = new Button(this);
        autoPlayBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean nv = !Prefs.clipVideoAutoPlay(MainActivity.this);
                Prefs.setClipVideoAutoPlay(MainActivity.this, nv);
                autoPlayBtn.setText("剪贴板视频自动播放：" + (nv ? "开" : "关") + "  ▼点击切换");
            }
        });
        autoPlayBtn.setText("剪贴板视频自动播放："
                + (Prefs.clipVideoAutoPlay(this) ? "开" : "关") + "  ▼点击切换");
        autoPlayBtn.setTextSize(11);
        autoPlayBtn.setSingleLine(false);
        autoPlayBtn.setMaxLines(2);
        autoPlayBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);

        // 载入当前分类配置到编辑框（播放器空串时用默认模板）
        class Helpers {
            String load(int c) {
                if (c == 1) {
                    String s = Prefs.playerIntentCfg(MainActivity.this);
                    return (s == null || s.trim().length() == 0) ? ExternalIme.DEFAULT_PLAYER_CFG : s;
                }
                String saved = Prefs.extIntentCfg(MainActivity.this);
                if (saved == null || saved.trim().length() == 0) {
                    String action = Prefs.extImeAction(MainActivity.this);
                    String extra = Prefs.extImeExtra(MainActivity.this);
                    String prefix = Prefs.extImePrefix(MainActivity.this);
                    saved = "A|" + action + "\nE|s|" + extra + "|"
                            + (prefix == null ? "" : prefix) + "%TEXT%";
                }
                return saved;
            }
            void refreshPresets() {
                presetRow.removeAllViews();
                String[] names = ExternalIme.presetNames(cat[0] == 1);
                for (int i = 0; i < names.length; i++) {
                    final String nm = names[i];
                    Button b = new Button(MainActivity.this);
                    b.setText(nm);
                    b.setTextSize(11);
                    b.setLayoutParams(cell());
                    b.setSingleLine(false);
                    b.setMaxLines(3);
                    b.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    b.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            cfgEt.setText(ExternalIme.presetCfg(nm));
                            toast("已填入「" + nm + "」模板，可修改后保存");
                        }
                    });
                    presetRow.addView(b, dlgLand
                            ? new LinearLayout.LayoutParams(dp(104), dp(64))
                            : cell());
                }
            }
            void applyCat() {
                catBtn.setText("分类：" + (cat[0] == 1 ? "播放器（MX Player）" : "输入法（中文兔/OK影视/ADB）")
                        + "  ▼切换");
                cfgEt.setText(load(cat[0]));
                refreshPresets();
            }
        }
        final Helpers h = new Helpers();

        catBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                cat[0] = cat[0] == 0 ? 1 : 0;
                h.applyCat();
            }
        });
        TextView tip = new TextView(this);
        tip.setTextSize(11);
        tip.setText("格式：A|action  M|activity(启动App，播放器用)/broadcast(默认)  "
                + "PKG|包名  CAT|分类  FLAG|十进制  DATA|uri  TYPE|mime  "
                + "E|类型|key|值(s/i/l/b/f)。%TEXT% = 本次文字/视频链接。\n"
                + "播放器默认 com.mxtech.videoplayer.ad，Pro 版改包名 .pro。");
        tip.setTextColor(0xFFAAAAAA);

        ScrollView sv = new ScrollView(this);
        sv.addView(cfgEt, new ScrollView.LayoutParams(-1, -2));

        // v80: 横屏两栏 —— 左列分类/预设/自动播放按钮，右列广播说明 + 编辑区
        if (dlgLand) {
            int scrH = getResources().getDisplayMetrics().heightPixels;
            int bodyH = Math.max(dp(200), Math.min((int) (scrH * 0.62f), dp(460)));
            LinearLayout body = new LinearLayout(this);
            body.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);
            left.addView(catBtn, new LinearLayout.LayoutParams(-1, dp(64)));
            android.widget.HorizontalScrollView phs = new android.widget.HorizontalScrollView(this);
            phs.setHorizontalScrollBarEnabled(false);
            phs.setClipChildren(false);
            phs.setClipToPadding(false);
            phs.addView(presetRow);
            left.addView(phs, new LinearLayout.LayoutParams(-1, dp(72)));
            left.addView(autoPlayBtn, new LinearLayout.LayoutParams(-1, dp(72)));
            right.addView(tip, new android.widget.LinearLayout.LayoutParams(-1, -2));
            right.addView(sv, new android.widget.LinearLayout.LayoutParams(-1, 0, 1));
            LinearLayout.LayoutParams lpL = new LinearLayout.LayoutParams(0, -1, 1f);
            LinearLayout.LayoutParams lpR = new LinearLayout.LayoutParams(0, -1, 1f);
            lpL.rightMargin = dp(6);
            body.addView(left, lpL);
            body.addView(right, lpR);
            root.addView(body, new android.widget.LinearLayout.LayoutParams(-1, bodyH));
        } else {
            root.addView(catBtn, lp(-1, dp(56), 0, 0, 0, dp(4)));
            root.addView(presetRow, lp(-1, dp(56), 0, 0, 0, dp(4)));
            root.addView(autoPlayBtn, lp(-1, dp(56), 0, 0, 0, dp(4)));
            root.addView(tip, new android.widget.LinearLayout.LayoutParams(-1, -2));
            root.addView(sv, new android.widget.LinearLayout.LayoutParams(-1, 0, 1));
        }
        h.applyCat();

        new DialogRemote.Builder(this)
                .setTitle("广播协议配置")
                .setView(root)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        String cfg = cfgEt.getText().toString();
                        if (cat[0] == 1) Prefs.setPlayerIntentCfg(MainActivity.this, cfg);
                        else Prefs.setExtIntentCfg(MainActivity.this, cfg);
                        toast((cat[0] == 1 ? "播放器" : "输入法") + "广播配置已保存");
                    }
                })
                .setNeutralButton("恢复默认", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        String def = cat[0] == 1 ? ExternalIme.DEFAULT_PLAYER_CFG : ExternalIme.DEFAULT_CFG;
                        cfgEt.setText(def);
                        if (cat[0] == 1) Prefs.setPlayerIntentCfg(MainActivity.this, def);
                        else Prefs.setExtIntentCfg(MainActivity.this, def);
                        toast("已恢复默认（" + (cat[0] == 1 ? "MX Player" : "中文兔") + "）");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        handler.removeCallbacks(autoAsk);
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从其他界面返回时，系统可能已经重新进入触摸模式，再退一次以保证遥控器可用
        try {
            View f = getCurrentFocus();
            if (f == null) {
                if (modeBtn != null) modeBtn.requestFocus();
            }
        } catch (Throwable ignored) {}
        refresh();
        // 等界面可见、服务把能力检测跑完再决定是否自动申请截屏授权
        handler.removeCallbacks(autoAsk);
        handler.postDelayed(autoAsk, 600);
    }

    /** 申请截屏授权（auto=true 表示界面自动发起，失败提示要更克制）。 */
    private void requestCapture(boolean auto) {
        if (android.os.Build.VERSION.SDK_INT < 21) {
            if (!auto) toast("截图授权需安卓 5.0+");
            return;
        }
        if (CaptureManager.authorized()) {
            if (!auto) toast("已授权，可直接截图");
            return;
        }
        try {
            if (!auto) L.i("手动申请截屏授权");
            CaptureManager.requestPermission(this, REQ_CAPTURE);
        } catch (Throwable t) {
            L.e("申请截屏授权失败: " + t);
            if (!auto) toast("无法弹出授权框：" + t);
        }
    }

    /** 把所有状态刷新到对应按钮上（无独立状态文本区）。 */
    private void refresh() {
        HtService s = HtService.instance;
        RootEnv e = s != null ? s.env : null;

        // 桌面模式按钮文案随 ht 桌面是否在运行切换
        if (deskModeBtn != null)
            deskModeBtn.setText(LauncherActivity.isAlive() ? "关闭桌面模式" : "启动桌面模式");

        // 按钮宽度只有约 1/3 屏，文案要短，否则会被截断成省略号
        modeBtn.setText("引擎 " + modeName(Prefs.mode(this))
                + (e != null && e.root ? "·R" : ""));

        boolean a11y = e != null && e.a11y;
        a11yBtn.setText("无障碍 " + (a11y ? "✓已开" : "✗点开"));

        // 截图优先走本地 screencap（无需 MediaProjection 授权）；不可用时才看投影令牌。
        boolean scReady = e != null && e.screencap;
        boolean proj = CaptureManager.authorized();
        if (scReady) captureBtn.setText("截屏 ✓免授权");
        else if (proj) captureBtn.setText("截屏 ✓已授权");
        else captureBtn.setText("截屏 ✗点授权");

        imeBtn.setText("输入法 " + (HtIme.isCurrent(this) ? "✓当前" : "点设置"));
        // 投屏（DLNA）：显示开关与运行状态
        boolean dlnaOn = Prefs.dlnaEnabled(this);
        DmServer dm = s != null ? s.dlna() : null;
        boolean dmAlive = dm != null && dm.isAlive();
        dlnaBtn.setText("投屏 " + (dlnaOn ? (dmAlive ? "✓接收中" : "·等待") : "✗已关"));

        channelBtn.setText("通道 " + channelShort(Prefs.inputChannel(this)));

        try { ChargeBoot.reloadAsync(); } catch (Throwable ignored) {}
        if (chargeOffBtn != null) {
            boolean bOn = ChargeBoot.cachedOn();
            boolean tOn = ChargeTimer.enabled(this);
            chargeOffBtn.setText("拔电关机 " + (bOn || tOn ? "✓" : "✗"));
        }

        // 只在内容变化时 setText：每秒全量重设 300 行会白耗主线程，也会把用户滚动位置顶回顶部
        String cur = L.snapshot();
        if (!cur.equals(lastLogText)) {
            lastLogText = cur;
            log.setText(cur);
            if (logSv != null) logSv.fullScroll(View.FOCUS_DOWN);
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

    /** 拔电关机按钮菜单：拔电关机开关 / 插电开机开关 / 恢复（插电开机恢复默认）。 */
    private void showChargeMenu() {
        final boolean tOn = ChargeTimer.enabled(this);
        final boolean bOn = ChargeBoot.cachedOn();
        final String[] items = {
                "拔电关机：" + (tOn ? "开" : "关"),
                "插电开机：" + (bOn ? "开" : "关"),
                "恢复（清除插电开机设置）"
        };
        new DialogRemote.Builder(this).setTitle("拔电关机").setItems(items,
                new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) {
                            boolean nv = !ChargeTimer.enabled(MainActivity.this);
                            ChargeTimer.setEnabled(MainActivity.this, nv);
                            toast(!nv ? "拔电关机已关" : "拔电关机已开");
                        } else if (which == 1) {
                            boolean on = ChargeBoot.isOn();
                            String r = ChargeBoot.set(!on);
                            toast(r);
                        } else {
                            String r = ChargeBoot.restore();
                            toast(r);
                        }
                        refresh();
                    }
                }).setNegativeButton("取消", null).show();
    }

    /** 投屏名称：可修改投屏端显示的设备名称，同时显示投屏地址。 */
    private void showDlnaNameDialog() {
        HtService svc = HtService.get();
        DmServer dm = svc == null ? null : svc.dlna();
        final String addr;
        if (dm == null || !dm.isAlive()) addr = "投屏未运行（先开启投屏）";
        else addr = "http://" + dm.ip() + ":" + dm.port() + "/description.xml";
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setText(Prefs.dlnaName(this));
        et.setHint("投屏端显示的名称");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(8), dp(12), dp(2));
        box.addView(et);
        TextView tv = new TextView(this);
        tv.setText("投屏地址：" + addr);
        tv.setTextSize(11);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(4), dp(8), dp(4), dp(4));
        box.addView(tv);
        new DialogRemote.Builder(this).setTitle("投屏名称 / 投屏地址").setView(box)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        String nm = et.getText().toString().trim();
                        if (nm.length() == 0) { toast("名称不能为空"); return; }
                        Prefs.setDlnaName(MainActivity.this, nm);
                        HtService s = HtService.get();
                        if (s != null) s.restartDlna();
                        toast("投屏名称已保存：" + nm);
                        refresh();
                    }
                })
                .setNegativeButton("取消", null).show();
    }

    /** 权限入口：应用详情（保活）与通知使用权（控制播放器）都在这一处，不额外占一行按钮。 */
    private void showPermMenu() {
        final String[] items = {
                "所有文件访问（sdcard 仓库）" + (hasFullStorage() ? " ✓已开" : " ✗点开"),
                "自启动管理（华为/荣耀专属页）",
                "应用详情（自启动 / 后台弹窗 / 省电）",
                "通知使用权（用会话控制 OK影视 播放）",
                "无障碍设置",
                "修改系统设置（全局亮度 ~亮度~sys）",
                "开机自启脚本 (sh)",
                "设置成系统默认桌面（ht 桌面）",
                "移动网络/SIM：" + (MobileControl.isOff(this) ? "已禁用（点此恢复）" : "正常（点此禁用）")
        };
        new DialogRemote.Builder(this)
                .setTitle("权限设置")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) openAllFilesAccess();
                        else if (which == 1) openStartupManager();
                        else if (which == 2) openAppDetails();
                        else if (which == 3) openNotificationAccess();
                        else if (which == 4) openAccessibility();
                        else if (which == 5) openWriteSettings();
                        else if (which == 6) showBootShDialog();
                        else if (which == 7) openHomeSettings();
                        else {
                            String r = MobileControl.isOff(MainActivity.this)
                                    ? MobileControl.restore(MainActivity.this)
                                    : MobileControl.disable(MainActivity.this);
                            toast(r);
                        }
                    }
                })
                .show();
    }

    /** 当前是否已有 sdcard 全盘访问权限（用于按钮显示状态）。 */
    private boolean hasFullStorage() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                return android.os.Environment.isExternalStorageManager();
            }
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
            }
            return true;
        } catch (Throwable t) { return false; }
    }

    /**
     * 申请「所有文件访问」权限：文件仓库默认根目录是 /sdcard/。
     * - Android 11+(API30+)：跳 MANAGE_APP_ALL_FILES_ACCESS_PERMISSION，用户手动开；
     * - Android 6-10：动态申请 READ/WRITE_EXTERNAL_STORAGE。
     */
    private void openAllFilesAccess() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                i.setData(Uri.parse("package:" + getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                toast("请给「ht服务端」打开「所有文件访问」，文件仓库即可用 /sdcard/ 全盘");
            } else if (android.os.Build.VERSION.SDK_INT >= 23) {
                requestPermissions(new String[]{
                        android.Manifest.permission.READ_EXTERNAL_STORAGE,
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                }, REQ_STORAGE);
                toast("请允许存储权限，文件仓库根目录为 /sdcard/");
            } else {
                toast("安卓 6 以下安装即授予存储权限，可直接使用");
            }
        } catch (Throwable t) {
            // 部分定制 ROM 无该 action，回退到应用详情
            toast("无法直达该文件权限页，请在应用详情里找「所有文件访问」：" + t);
            openAppDetails();
        }
    }

    /**
     * 开机自启 sh 脚本对话框：
     * 选目录 → 列出该目录 .sh 多选（可多选）+ 总开关。
     */
    private void showBootShDialog() {
        final String[] opts = {
                "总开关：" + (Prefs.bootShEnabled(this) ? "✓开" : "✗关") + "（点一下切换）",
                "开环子目录：" + (Prefs.bootShDir(this).length() == 0 ? "（仓库根）" : Prefs.bootShDir(this)),
                "选脚本（多选）"
        };
        new DialogRemote.Builder(this)
                .setTitle("开机自启脚本")
                .setItems(opts, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) {
                            boolean nv = !Prefs.bootShEnabled(MainActivity.this);
                            Prefs.setBootShEnabled(MainActivity.this, nv);
                            toast("开机脚本=" + (nv ? "开" : "关"));
                            showBootShDialog();
                        } else if (which == 1) {
                            final EditText et = new EditText(MainActivity.this);
                            et.setText(Prefs.bootShDir(MainActivity.this));
                            et.setHint("相对路径，如 scripts 或 Download/scripts");
                            new DialogRemote.Builder(MainActivity.this)
                                    .setTitle("开机脚本目录")
                                    .setView(et)
                                    .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                                        public void onClick(android.content.DialogInterface dd, int w) {
                                            Prefs.setBootShDir(MainActivity.this, et.getText().toString().trim());
                                            showBootShDialog();
                                        }
                                    })
                                    .setNegativeButton("取消", null)
                                    .show();
                        } else {
                            pickBootShScripts();
                        }
                    }
                })
                .show();
    }

    /** 列出 bootShDir 下的 .sh，多选（多选框）。 */
    private void pickBootShScripts() {
        FileManager fm = HtService.sFileManager;
        if (fm == null) {
            toast("服务尚未就绪，稍后再试");
            return;
        }
        final java.util.List<String> all = BootSh.listFolder(fm, Prefs.bootShDir(this));
        if (all.isEmpty()) {
            toast("该目录下没有 .sh 脚本：" + Prefs.bootShDir(this));
            return;
        }
        java.util.Set<String> cur = new java.util.HashSet<String>();
        String l = Prefs.bootShList(this);
        if (l != null) for (String x : l.split(",")) if (x != null && x.trim().length() > 0) cur.add(x.trim());
        final boolean[] checked = new boolean[all.size()];
        for (int i = 0; i < all.size(); i++) checked[i] = cur.contains(all.get(i));
        new DialogRemote.Builder(this)
                .setTitle("选开机要跑的脚本（多选）")
                .setMultiChoiceItems(all.toArray(new String[0]), checked,
                        new android.content.DialogInterface.OnMultiChoiceClickListener() {
                            public void onClick(android.content.DialogInterface dd, int i, boolean isChecked) {
                                checked[i] = isChecked;
                            }
                        })
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface dd, int w) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < all.size(); i++) {
                            if (!checked[i]) continue;
                            if (sb.length() > 0) sb.append(',');
                            sb.append(all.get(i));
                        }
                        Prefs.setBootShList(MainActivity.this, sb.toString());
                        Prefs.setBootShEnabled(MainActivity.this, sb.length() > 0);
                        toast("开机脚本已保存: " + sb);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 打开「修改系统设置」授权页：全局亮度 ~亮度~sys 需要 WRITE_SETTINGS。 */
    private void openWriteSettings() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS);
                i.setData(Uri.parse("package:" + getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } else {
                openAppDetails();
            }
            toast("请给「ht服务端」打开「修改系统设置」");
        } catch (Throwable t) {
            toast("无法打开系统设置授权页：" + t);
        }
    }

    /** 打开「通知使用权」列表：开启后服务端才能拿到 MediaSession 控制播放。 */
    private void openNotificationAccess() {
        try {
            Intent i;
            if (android.os.Build.VERSION.SDK_INT >= 22) {
                i = new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
            } else {
                i = new Intent("android.settings.ACTION_SECURITY_SETTINGS");
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            toast("请开启「ht服务端」的通知使用权（用于控制播放器）");
        } catch (Throwable t) {
            toast("无法打开通知使用权设置：" + t);
        }
    }

    /**
     * 「自启动管理」直达入口。
     *
     * <p>华为 / 荣耀 EMUI（以及 MagicUI / HarmonyOS）把「自启动」放在
     * 设置→应用→应用管理→应用→启动管理，不在
     * 应用详情里，普通的 ACTION_APPLICATION_DETAILS_SETTINGS 拿不到。
     * 实测（BLA-AL00 / EMUI 9.1 → Android 9）该页面对应：
     * <pre>
     * com.huawei.systemmanager/.appcontrol.activity.StartupAppControlActivity
     * 动作：huawei.intent.action.HSM_STARTUPAPP_MANAGER
     * </pre>
     * 它属于 com.huawei.systemmanager（非系统 Settings），所以必须先用类名直达，
     * 失败再按动作、再按各匠商回退。
     */
    private void openStartupManager() {
        java.util.List<Intent> candidates = new java.util.ArrayList<Intent>();
        // 1) 华为 / 荣耀 EMUI / MagicUI / HarmonyOS：启动管理专用页
        Intent a = new Intent();
        a.setComponent(new android.content.ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"));
        candidates.add(a);
        // 2) 同一页面的动作入口（不同 EMUI 版本类名有差异）
        candidates.add(new Intent("huawei.intent.action.HSM_STARTUPAPP_MANAGER"));
        candidates.add(new Intent("huawei.intent.action.HSM_BOOTAPP_MANAGER"));
        // 3) 小米 MIUI / HyperOS：自启动管理
        candidates.add(new Intent().setComponent(new android.content.ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity")));
        // 4) OPPO / realme ColorOS：自动启动管理
        candidates.add(new Intent().setComponent(new android.content.ComponentName(
                "com.coloros.safecenter",
                "com.coloros.safecenter.permission.startup.StartupAppListActivity")));
        // 5) vivo FuntouchOS / OriginOS：自动启动
        candidates.add(new Intent().setComponent(new android.content.ComponentName(
                "com.iqoo.secure",
                "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")));
        // 6) 通用兜底：应用详情页
        Intent d = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        d.setData(Uri.parse("package:" + getPackageName()));
        candidates.add(d);

        for (Intent i : candidates) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                toast("在「启动管理」里找到「ht服务端」并开启：自动启动 + 关联启动 + 后台活动");
                return;
            } catch (Throwable t) {
                // 该入口不存在，试下一个
            }
        }
        toast("无法打开启动管理页，请手动进：设置→应用→应用管理→本应用→启动管理");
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

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            boolean ok = grantResults != null && grantResults.length > 0;
            for (int i = 0; i < grantResults.length; i++) {
                if (grantResults[i] != android.content.pm.PackageManager.PERMISSION_GRANTED) { ok = false; break; }
            }
            L.i("存储权限申请结果: " + (ok ? "已授予" : "被拒绝"));
            toast(ok ? "存储权限已授予，文件仓库用 /sdcard/ 根目录" : "存储权限被拒，文件仓库回退私有目录");
            refresh();
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    /** 所有按钮（按创建顺序），用于遥控器方向键在按钮间切焦点。 */
    private final java.util.List<Button> navBtns = new java.util.ArrayList<Button>();

    /** 触摸单击立即触发（避免 focusableInTouchMode 首击只吃焦点），长按/拖动仍走原逻辑。 */
    private void fastTouch(final View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            long downAt; boolean moved; float downX, downY, prevY;
            android.widget.ScrollView sc;
            public boolean onTouch(View view, android.view.MotionEvent e) {
                int a = e.getAction();
                if (a == android.view.MotionEvent.ACTION_DOWN) {
                    downAt = System.currentTimeMillis();
                    downX = e.getX(); downY = e.getY(); prevY = downY;
                    moved = false;
                    sc = findScroll(view);
                    view.setPressed(true);
                    return true;
                }
                if (a == android.view.MotionEvent.ACTION_MOVE) {
                    if (!moved && (Math.abs(e.getY() - downY) > dp(12)
                            || Math.abs(e.getX() - downX) > dp(12))) moved = true;
                    if (moved) {
                        view.setPressed(false);
                        if (sc != null) {
                            int dy = (int) (prevY - e.getY());
                            if (dy != 0) sc.scrollBy(0, dy);
                        }
                    }
                    prevY = e.getY();
                    return true;
                }
                if (a == android.view.MotionEvent.ACTION_CANCEL) {
                    view.setPressed(false);
                    return true;
                }
                if (a == android.view.MotionEvent.ACTION_UP) {
                    view.setPressed(false);
                    if (moved) return true;
                    long dt = System.currentTimeMillis() - downAt;
                    if (dt >= 450 && view.performLongClick()) return true;
                    view.performClick();
                    return true;
                }
                return false;
            }
        });
    }

    private android.widget.ScrollView findScroll(View v) {
        android.view.ViewParent p = v.getParent();
        while (p != null) {
            if (p instanceof android.widget.ScrollView) return (android.widget.ScrollView) p;
            p = p.getParent();
        }
        return null;
    }

    /** v66: 沙发桌面式发光阴影按钮背景（统一所有按钮选中态）。 */
    private StateListDrawable glowBg(int normal, int glowColor, int radiusPx) {
        StateListDrawable sd = new StateListDrawable();
        float dens = getResources().getDisplayMetrics().density;
        float rd = radiusPx / dens;
        sd.addState(new int[]{android.R.attr.state_focused},
                new GlowDrawable(rd, normal, glowColor, dens, true));
        sd.addState(new int[]{android.R.attr.state_pressed},
                new GlowDrawable(rd, normal, glowColor, dens, true));
        sd.addState(new int[]{}, new GlowDrawable(rd, normal, glowColor, dens, false));
        return sd;
    }

    private Button mkBtn() {
        Button b = new Button(this);
        b.setTextSize(12f);
        // 电视/盒子上用物理遥控器方向键选控件：默认触摸模式下 Button
        // 是不可获得焦点的，必须显式 setFocusableInTouchMode(true)。
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        // 压缩上下留白：Button 默认 style 自带较大的 minHeight 与内边距，
        // 9 行按钮时日志区被挤到只剩几行，这里统一收窄。
        b.setMinimumHeight(dp(30));
        b.setMinHeight(dp(30));
        b.setMinimumWidth(0);
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setTextColor(0xFFFFFFFF);
        b.setBackgroundDrawable(glowBg(0xFF1F2937, 0xFF2DD4BF, dp(10)));
        fastTouch(b);
        navBtns.add(b);
        return b;
    }

    /** 一行容器在父布局中的参数：满宽、固定高度、统一下边距（由 44/6 收窄到 36/4）。 */
    private LinearLayout.LayoutParams rowFull() {
        return lp(-1, dp(36), 0, 0, 0, dp(4));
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

    /** 生成下载 ht遥控 的二维码（手机扫码 -> http://<本机IP>:<端口>/htremote.apk）。 */
    private void showHtRemoteQr() {
        String ip = LanNet.localIpv4();
        if (ip == null) { toast("当前没有局域网 IP，无法生成下载地址"); return; }
        int port = Prefs.cmdPort(this);
        final String url = "http://" + ip + ":" + port + "/htremote.apk";
        // v121: 二维码按屏幕尺寸自适应，不再写死 260dp（小屏/低分辨率会被裁切或挤掉按钮）
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int minSide = Math.min(dm.widthPixels, dm.heightPixels);
        int qrPx = Math.min(dp(260), (int) (minSide * 0.42f));
        int maxByH = (int) (dm.heightPixels * 0.80f) - dp(110);
        if (qrPx > maxByH) qrPx = Math.max(dp(120), maxByH);
        if (qrPx < dp(120)) qrPx = dp(120);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(6));
        try {
            QrCode qr = QrCode.encode(url);
            android.widget.ImageView iv = new android.widget.ImageView(this);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            iv.setImageBitmap(qr.toBitmap(qrPx, 3, 0xFF000000, 0xFFFFFFFF));
            box.addView(iv, new LinearLayout.LayoutParams(qrPx, qrPx));
        } catch (Throwable t) {
            TextView err = new TextView(this);
            err.setText("二维码生成失败：" + t);
            box.addView(err);
        }
        TextView tv = new TextView(this);
        tv.setText("手机扫码下载「ht遥控」" + (char)10 + url + (char)10 + (char)10 + "手机需与电视在同一局域网");
        tv.setTextColor(0xFFE8EDF5);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setGravity(Gravity.CENTER);
        tv.setTextIsSelectable(true);
        tv.setMaxWidth(Math.max(dp(160), dm.widthPixels - dp(60)));
        box.addView(tv);
        // 外面包一层 ScrollView：极小屏也能完整滚动看到二维码与网址
        ScrollView sv = new ScrollView(this);
        sv.addView(box, new ScrollView.LayoutParams(-1, -2));
        new DialogRemote.Builder(this).setTitle("下载 ht遥控").setView(sv)
                .setPositiveButton("关闭", null).show();
    }

    /** 设置成系统桌面：华为 EMUI 9 走专项引导，其它机型打开「主屏幕」选择页。 */
    private void openHomeSettings() {
        // v114: 华为 EMUI 9 起官方禁止第三方桌面设为默认（设置页里没有本应用），
        // 需先停用华为桌面（可逆）。有 root / 本地 ADB 时可一键完成，否则给出可复制的 ADB 命令。
        if (isHuaweiHomeBlocked()) {
            showHuaweiHomeDialog();
            return;
        }
        openHomeSettingsRaw();
    }

    /** v114: 华为/荣耀且装有华为桌面时返回 true（EMUI 9 起封锁第三方默认桌面）。 */
    private boolean isHuaweiHomeBlocked() {
        String mf = android.os.Build.MANUFACTURER == null ? "" : android.os.Build.MANUFACTURER.toUpperCase(java.util.Locale.US);
        if (!mf.contains("HUAWEI") && !mf.contains("HONOR")) return false;
        return findHuaweiLauncherPkg() != null;
    }

    private String findHuaweiLauncherPkg() {
        try {
            java.util.List<android.content.pm.PackageInfo> pkgs = getPackageManager().getInstalledPackages(0);
            for (android.content.pm.PackageInfo pi : pkgs) {
                String p = pi.packageName == null ? "" : pi.packageName.toLowerCase(java.util.Locale.US);
                if (p.contains("huawei") && p.contains("launcher")) return pi.packageName;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** v120: 华为默认桌面引导 —— EMUI 9 的 pm/cmd 均被 PMS 白名单拒绝，改用无障碍桌面接管。 */
    private void showHuaweiHomeDialog() {
        final String hwPkg = findHuaweiLauncherPkg();
        final String pkg = hwPkg == null ? "com.huawei.android.launcher" : hwPkg;
        final String adbCmd = "adb shell pm disable-user " + pkg + "\n"
                + "adb shell cmd package set-home-activity com.htserver/.LauncherActivity";
        final boolean takeover = HtAccessibility.isTakeoverEnabled(this);
        final String msg = "华为 EMUI 9 起从系统 PackageManagerService 封锁第三方默认桌面：\n"
                + "• pm disable-user " + pkg + " → Error: not allowed to disable this package\n"
                + "• cmd package set-home-activity → not allowed to be home on user 0\n"
                + "即使有 root 也会被系统白名单拦下，Nova / Neo Launcher 等同样如此，并非本应用配置问题。\n\n"
                + "推荐开启「桌面接管」：已授权的无障碍服务在按 Home 键、开机或清理后台回到华为桌面时，"
                + "自动把 ht 桌面拉回前台；不改系统文件、可随时关闭。\n\n"
                + "（下方 ADB 命令仅供非封锁机型或排查，本机 EMUI 9 大概率同样被拒）";
        new DialogRemote.Builder(this)
                .setTitle("华为桌面限制")
                .setMessage(msg)
                .setPositiveButton(takeover ? "桌面接管已开启" : "启用桌面接管（推荐）",
                        new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (HtAccessibility.isTakeoverEnabled(MainActivity.this)) {
                            toast("桌面接管已在运行，按 Home 键即可验证");
                            return;
                        }
                        HtAccessibility.setTakeoverEnabled(MainActivity.this, true);
                        if (!HtAccessibility.isReady()) {
                            toast("已开启接管开关，请先在系统设置中授权无障碍服务");
                            try {
                                startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                            } catch (Throwable ignored) {}
                        } else {
                            HtAccessibility.bringLauncherFront(MainActivity.this);
                            toast("已启用桌面接管，按 Home 键会自动回到 ht 桌面");
                        }
                    }
                })
                .setNeutralButton(takeover ? "关闭桌面接管" : "复制 ADB 命令",
                        new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (takeover) {
                            HtAccessibility.setTakeoverEnabled(MainActivity.this, false);
                            toast("已关闭桌面接管");
                        } else {
                            copyText(adbCmd);
                        }
                    }
                })
                .setNegativeButton("打开系统设置", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) { openHomeSettingsRaw(); }
                })
                .show();
    }

    private void copyText(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ht-server", s));
                toast("ADB 命令已复制");
            }
        } catch (Throwable t) { toast("复制失败，请手动记录命令"); }
    }

    /** 原「设置成系统桌面」入口：打开「主屏幕」选择页，低版本回退到 Home 选择器。 */
    private void openHomeSettingsRaw() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_HOME_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            toast("请选择「ht 服务端」作为默认主屏幕");
        } catch (Throwable t) {
            // 低版本没有 ACTION_HOME_SETTINGS：用选择器直接弹 Home 候选
            try {
                Intent pick = new Intent(Intent.ACTION_MAIN);
                pick.addCategory(Intent.CATEGORY_HOME);
                startActivity(Intent.createChooser(pick, "选择默认主屏幕"));
            } catch (Throwable t2) {
                toast("无法打开桌面设置");
            }
        }
    }
}
