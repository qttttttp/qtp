package com.htserver;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;

/** ht 桌面（参考 OneTV 首页）：无可折叠时钟架，右上角圆形控制按钮；主体为可滚动的大图标网格；上滑弹出应用抽屉。 */
public class LauncherActivity extends Activity {

    static class Tile {
        String name;
        String pkg;
        String act;
        boolean autorun;
    }

    final List<Tile> tiles = new ArrayList<Tile>();
    SharedPreferences sp;
    final Handler ui = new Handler(Looper.getMainLooper());
    FrameLayout root;
    ScrollView scroll;
    LinearLayout grid;
    LinearLayout drawer;
    ScrollView drawerScroll;
    int cols = 4;
    int tileH, tileGap;
    int panelH;
    float downY;
    boolean dragging;
    boolean autoDone = false;
    TextView clockTv, dateTv;
    final android.content.BroadcastReceiver wpReceiver = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context c, android.content.Intent i) {
            applyWallpaper();
        }
    };

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try { requestWindowFeature(android.view.Window.FEATURE_NO_TITLE); } catch (Throwable ignored) {}
        super.onCreate(savedInstanceState);
        enterImmersive();
        sp = getSharedPreferences("ht_launcher", MODE_PRIVATE);
        tileH = dp(150);
        tileGap = dp(14);
        try { getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); } catch (Throwable ignored) {}
        try {
            android.content.IntentFilter f = new android.content.IntentFilter("com.htserver.WALLPAPER_CHANGED");
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(wpReceiver, f, android.content.Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(wpReceiver, f);
            }
        } catch (Throwable ignored) {}
        loadTiles();
        buildUi();
        installImmersiveWatch();
        enterImmersive();
        ui.postDelayed(autoRunRunnable, 800L);
        ui.post(clockRunnable);
    }

    private void enterImmersive() {
        try {
            android.view.Window w = getWindow();
            w.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                    WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.hide(android.view.WindowInsets.Type.statusBars()
                            | android.view.WindowInsets.Type.navigationBars());
                    c.setSystemBarsBehavior(
                            android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            }
            // 所有版本都调：部分 ROM（MIUI/EMUI）对 WindowInsetsController 实现不全
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
        } catch (Throwable ignored) {}
    }

    /** 系统栏（状态栏/导航栏）被呼出后自动重新隐藏。 */
    private void installImmersiveWatch() {
        try {
            getWindow().getDecorView().setOnSystemUiVisibilityChangeListener(
                    new View.OnSystemUiVisibilityChangeListener() {
                        public void onSystemUiVisibilityChange(int vis) {
                            if ((vis & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0
                                    || (vis & View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0) {
                                ui.postDelayed(new Runnable() {
                                    public void run() { enterImmersive(); }
                                }, 800L);
                            }
                        }
                    });
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        enterImmersive();
        ui.postDelayed(new Runnable() { public void run() { enterImmersive(); } }, 500L);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersive();
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(wpReceiver); } catch (Throwable ignored) {}
        ui.removeCallbacks(autoRunRunnable);
        ui.removeCallbacks(clockRunnable);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (drawer != null && drawer.getVisibility() == View.VISIBLE) { closeDrawer(); return; }
    }

    final Runnable autoRunRunnable = new Runnable() {
        public void run() {
            if (autoDone) return;
            autoDone = true;
            long last = sp.getLong("autorun_at", 0L);
            if (System.currentTimeMillis() - last < 60000L) return;
            sp.edit().putLong("autorun_at", System.currentTimeMillis()).commit();
            final List<Integer> ids = new ArrayList<Integer>();
            for (int i = 0; i < tiles.size(); i++) if (tiles.get(i).autorun) ids.add(Integer.valueOf(i));
            for (int k = 0; k < ids.size(); k++) {
                final int idx = ids.get(k).intValue();
                ui.postDelayed(new Runnable() { public void run() { launchTile(idx); } }, 1200L + k * 900L);
            }
        }
    };

    final Runnable clockRunnable = new Runnable() {
        public void run() {
            updateClock();
            ui.postDelayed(this, 30000L);
        }
    };

    void updateClock() {
        Date now = new Date();
        if (clockTv != null) clockTv.setText(new SimpleDateFormat("HH:mm").format(now));
        if (dateTv != null) dateTv.setText(new SimpleDateFormat("M月d日 EEEE").format(now));
    }

    // ------------------------------------------------------------ UI

    void buildUi() {
        root = new FrameLayout(this) {
            @Override
            protected void onDraw(android.graphics.Canvas canvas) {
                android.graphics.drawable.Drawable bg = getBackground();
                if (bg != null) bg.draw(canvas);
                else { canvas.drawColor(0xFF0B1220); }
                super.onDraw(canvas);
            }
        };
        root.setBackgroundColor(0xFF0B1220);
        applyWallpaper();

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(28), dp(30), dp(28), dp(30));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.CENTER);
        header.setPadding(0, 0, 0, dp(18));

        clockTv = new TextView(this);
        clockTv.setTextColor(0xFFFFFFFF);
        clockTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 68);
        clockTv.setGravity(Gravity.CENTER);
        clockTv.setShadowLayer(8f, 0f, 3f, 0xAA000000);

        dateTv = new TextView(this);
        dateTv.setTextColor(0xFFB6C2D4);
        dateTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        dateTv.setGravity(Gravity.CENTER);
        dateTv.setPadding(0, dp(4), 0, 0);

        header.addView(clockTv);
        header.addView(dateTv);
        content.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        content.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        scroll.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        updateClock();

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        root.addView(scroll, slp);

        // 右上角圆形控制按钮（参考 OneTV controlButton）
        Button ctrl = new Button(this);
        ctrl.setText("≡");
        ctrl.setTextColor(0xFFFFFFFF);
        ctrl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        ctrl.setAllCaps(false);
        ctrl.setPadding(0, 0, 0, 0);
        ctrl.setFocusable(true);
        ctrl.setFocusableInTouchMode(true);
        GradientDrawable cbg = new GradientDrawable();
        cbg.setShape(GradientDrawable.OVAL);
        cbg.setColor(0xFF1F2937);
        ctrl.setBackground(cbg);
        ctrl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showControlMenu(); }
        });
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(dp(60), dp(60));
        clp.gravity = Gravity.TOP | Gravity.END;
        clp.topMargin = dp(14);
        clp.rightMargin = dp(18);
        root.addView(ctrl, clp);

        // 上滑应用抽屉
        panelH = getResources().getDisplayMetrics().heightPixels * 3 / 4;
        drawer = new LinearLayout(this);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setBackgroundColor(0xF20E1420);
        drawer.setPadding(dp(26), dp(16), dp(26), dp(16));

        LinearLayout dHead = new LinearLayout(this);
        dHead.setOrientation(LinearLayout.HORIZONTAL);
        dHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView dTitle = new TextView(this);
        dTitle.setText("全部应用");
        dTitle.setTextColor(0xFFFFFFFF);
        dTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        dTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button dServer = smallBtn("ht-server");
        dServer.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(LauncherActivity.this, PanelActivity.class)); }
        });
        Button dClose = smallBtn("关闭");
        dClose.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { closeDrawer(); } });
        LinearLayout.LayoutParams dbp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        dbp.leftMargin = dp(8);
        dHead.addView(dTitle);
        dHead.addView(dServer, dbp);
        dHead.addView(dClose, dbp);
        drawer.addView(dHead, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        drawerScroll = new ScrollView(this);
        drawerScroll.setVerticalScrollBarEnabled(false);
        drawer.addView(drawerScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, panelH);
        dlp.gravity = Gravity.BOTTOM;
        root.addView(drawer, dlp);
        drawer.setVisibility(View.GONE);

        setContentView(root);
        renderTiles();
    }

    /** 整屏事件拦截：上滑超过阈值（含底部向上滑）就拉起应用抽屉（OneTV 下拉/上滑抽屉交互）。 */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        boolean drawerOpen = drawer != null && drawer.getVisibility() == View.VISIBLE;
        if (a == MotionEvent.ACTION_DOWN) {
            downY = e.getY();
            dragging = false;
        } else if (a == MotionEvent.ACTION_MOVE) {
            if (downY - e.getY() > dp(80)) dragging = true;
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            if (dragging && downY - e.getY() > dp(110)) {
                if (!drawerOpen) openDrawer();
                else if (drawerScroll != null && drawerScroll.getScrollY() <= 0) closeDrawer();
            }
            dragging = false;
        }
        return super.dispatchTouchEvent(e);
    }

    void renderTiles() {
        grid.removeAllViews();
        List<View> all = new ArrayList<View>();
        for (int i = 0; i < tiles.size(); i++) {
            final int idx = i;
            Tile t = tiles.get(i);
            Button b = tileBtn(t);
            b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { launchTile(idx); } });
            b.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) { tileMenu(idx); return true; }
            });
            all.add(b);
        }
        Button add = plainTileBtn("＋", true, 30);
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickAppFor(-1); }
        });
        all.add(add);

        int n = all.size();
        int rows = (n + cols - 1) / cols;
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, tileH);
            rlp.topMargin = r == 0 ? 0 : tileGap;
            row.setLayoutParams(rlp);
            for (int c = 0; c < cols; c++) {
                int k = r * cols + c;
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, tileH, 1f);
                cp.leftMargin = c == 0 ? 0 : tileGap / 2;
                cp.rightMargin = c == cols - 1 ? 0 : tileGap / 2;
                if (k < n) row.addView(all.get(k), cp);
                else row.addView(new View(this), cp);
            }
            grid.addView(row);
        }
        if (n > 0) all.get(0).requestFocus();
    }

    Button tileBtn(Tile t) {
        Button b = plainTileBtn(t.name == null ? "" : t.name, false, 20);
        if (t.pkg != null && t.pkg.length() > 0) {
            try {
                Drawable d = getPackageManager().getApplicationIcon(t.pkg);
                int sz = dp(64);
                d.setBounds(0, 0, sz, sz);
                b.setCompoundDrawables(null, d, null, null);
                b.setCompoundDrawablePadding(dp(10));
            } catch (Throwable ignored) {}
        }
        return b;
    }

    Button plainTileBtn(String label, boolean accent, int sp2) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp2);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(false);
        b.setMaxLines(2);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setBackgroundDrawable(roundBg(accent ? 0xFF0EA5A4 : 0xFF1F2937, accent ? 0xFF14B8A6 : 0xFF3B82F6, dp(16)));
        return b;
    }

    Button smallBtn(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        b.setBackgroundDrawable(roundBg(0xFF1F2937, 0xFF3B82F6, dp(10)));
        return b;
    }

    StateListDrawable roundBg(int normal, int focus, int r) {
        StateListDrawable sd = new StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_focused}, round(focus, r));
        sd.addState(new int[]{android.R.attr.state_pressed}, round(focus, r));
        sd.addState(new int[]{}, round(normal, r));
        return sd;
    }

    GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        return g;
    }

    // ------------------------------------------------------------ 控制菜单

    void showControlMenu() {
        final String[] items = {"ht-server 面板", "全部应用", "新增桌面按钮", "重新加载桌面",
                "网络设置", "信号源", "打开安卓系统设置"};
        new AlertDialog.Builder(this).setTitle("ht 桌面").setItems(items, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) startActivity(new Intent(LauncherActivity.this, PanelActivity.class));
                else if (w == 1) openDrawer();
                else if (w == 2) pickAppFor(-1);
                else if (w == 3) renderTiles();
                else if (w == 4) openSys(android.provider.Settings.ACTION_WIFI_SETTINGS, "网络设置");
                else if (w == 5) openInputSource();
                else openSys(android.provider.Settings.ACTION_SETTINGS, "系统设置");
            }
        }).setNegativeButton("取消", null).show();
    }

    void openSys(String action, String name) {
        try {
            Intent i = new Intent(action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            try {
                Intent i2 = new Intent(android.provider.Settings.ACTION_SETTINGS);
                i2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i2);
            } catch (Throwable t2) {
                toast("无法打开" + name);
            }
        }
    }

    /** 信号源：先试电视设置入口，再试常见输入源 action，都不行回退系统设置。 */
    void openInputSource() {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            i.setPackage("com.android.tv.settings");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return;
        } catch (Throwable ignored) {}
        String[] acts = {"android.settings.TV_INPUT_SETTINGS", "com.android.tv.settings.INPUTS", "android.intent.action.INPUT_SOURCE"};
        for (int k = 0; k < acts.length; k++) {
            try {
                Intent i = new Intent(acts[k]);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (Throwable ignored) {}
        }
        openSys(android.provider.Settings.ACTION_SETTINGS, "信号源");
    }

    // ------------------------------------------------------------ 抽屉

    void openDrawer() {
        fillDrawer();
        drawer.setVisibility(View.VISIBLE);
        drawer.bringToFront();
        try { if (drawerScroll != null) drawerScroll.scrollTo(0, 0); } catch (Throwable ignored) {}
    }

    void closeDrawer() {
        if (drawer != null) drawer.setVisibility(View.GONE);
    }

    void fillDrawer() {
        List<ResolveInfo> ris = loadApps();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(12), 0, 0);
        int dcols = 5;
        int cellH = dp(110);
        int gap = dp(12);
        int rows = (ris.size() + dcols - 1) / dcols;
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, cellH);
            if (r > 0) rlp.topMargin = gap;
            row.setLayoutParams(rlp);
            for (int c = 0; c < dcols; c++) {
                int k = r * dcols + c;
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, cellH, 1f);
                cp.leftMargin = c == 0 ? 0 : gap / 2;
                cp.rightMargin = c == dcols - 1 ? 0 : gap / 2;
                if (k < ris.size()) {
                    ResolveInfo ri = ris.get(k);
                    final String label = String.valueOf(ri.loadLabel(getPackageManager()));
                    final String pkg = ri.activityInfo.packageName;
                    final String act = ri.activityInfo.name;
                    Button b = appCellBtn(label, pkg);
                    b.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { launchPkg(pkg, act); }
                    });
                    b.setOnLongClickListener(new View.OnLongClickListener() {
                        public boolean onLongClick(View v) { addTileByApp(label, pkg, act); return true; }
                    });
                    row.addView(b, cp);
                } else {
                    row.addView(new View(this), cp);
                }
            }
            box.addView(row);
        }
        drawerScroll.removeAllViews();
        drawerScroll.addView(box);
    }

    Button appCellBtn(String label, String pkg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(6), dp(6), dp(6), dp(6));
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setBackgroundDrawable(roundBg(0xFF1F2937, 0xFF3B82F6, dp(12)));
        try {
            Drawable d = getPackageManager().getApplicationIcon(pkg);
            int sz = dp(44);
            d.setBounds(0, 0, sz, sz);
            b.setCompoundDrawables(null, d, null, null);
            b.setCompoundDrawablePadding(dp(6));
        } catch (Throwable ignored) {}
        return b;
    }

    void addTileByApp(String label, String pkg, String act) {
        Tile t = new Tile();
        t.name = label;
        t.pkg = pkg;
        t.act = act;
        t.autorun = false;
        tiles.add(t);
        saveTiles();
        renderTiles();
        closeDrawer();
        toast("已添加「" + label + "」到桌面");
    }

    // ------------------------------------------------------------ 启动 / 菜单

    void launchTile(int idx) {
        if (idx < 0 || idx >= tiles.size()) return;
        Tile t = tiles.get(idx);
        if (t.pkg == null || t.pkg.length() == 0) { toast("未设置应用"); return; }
        launchPkg(t.pkg, t.act);
    }

    void launchPkg(String pkg, String act) {
        try {
            Intent i;
            if (act != null && act.length() > 0) {
                i = new Intent();
                i.setComponent(new ComponentName(pkg, act));
            } else {
                i = new Intent(Intent.ACTION_MAIN);
                i.addCategory(Intent.CATEGORY_LAUNCHER);
                i.setPackage(pkg);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ex) {
            toast("打开失败：" + pkg);
        }
    }

    void tileMenu(final int idx) {
        final Tile t = tiles.get(idx);
        final String[] items = {
                "修改名称（当前：" + t.name + "）",
                "选择应用（当前：" + (t.pkg == null ? "未设置" : t.pkg) + "）",
                "桌面启动时运行：" + (t.autorun ? "开" : "关"),
                "删除这个按钮"
        };
        new AlertDialog.Builder(this).setTitle("按钮菜单").setItems(items, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) renameTile(idx);
                else if (w == 1) pickAppFor(idx);
                else if (w == 2) { t.autorun = !t.autorun; saveTiles(); toast("桌面启动时运行：" + (t.autorun ? "开" : "关")); }
                else if (w == 3) { tiles.remove(idx); saveTiles(); renderTiles(); }
            }
        }).setNegativeButton("取消", null).show();
    }

    void renameTile(final int idx) {
        final Tile t = tiles.get(idx);
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setText(t.name == null ? "" : t.name);
        new AlertDialog.Builder(this).setTitle("修改按钮名称").setView(et)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String s = et.getText().toString().trim();
                        if (s.length() > 0) t.name = s;
                        saveTiles();
                        renderTiles();
                    }
                })
                .setNegativeButton("取消", null).show();
    }

    /** 选应用：筛选框 + 多列（图标+名称），第三方在前、系统在后；选中后列出该应用的内部可启动页面。 */
    void pickAppFor(final int idx) {
        final List<ResolveInfo> ris = loadApps();
        if (ris.isEmpty()) { toast("未找到可启动的应用"); return; }

        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText filter = new EditText(this);
        filter.setSingleLine(true);
        filter.setHint("输入名称筛选…");
        filter.setTextColor(0xFFE8EDF5);
        filter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);

        final int pcols = 4;
        final int cellH = dp(96);
        final int gap = dp(10);

        final ScrollView sv = new ScrollView(this);
        final LinearLayout gridBox = new LinearLayout(this);
        gridBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(gridBox);

        final LauncherActivity self = LauncherActivity.this;
        final Runnable refill = new Runnable() {
            public void run() {
                gridBox.removeAllViews();
                String kw = filter.getText().toString().trim().toLowerCase();
                List<ResolveInfo> shown = new ArrayList<ResolveInfo>();
                for (int i = 0; i < ris.size(); i++) {
                    ResolveInfo ri = ris.get(i);
                    String lab = String.valueOf(ri.loadLabel(getPackageManager()));
                    if (kw.length() == 0 || lab.toLowerCase().indexOf(kw) >= 0
                            || ri.activityInfo.packageName.toLowerCase().indexOf(kw) >= 0) shown.add(ri);
                }
                int rows = (shown.size() + pcols - 1) / pcols;
                for (int r = 0; r < rows; r++) {
                    LinearLayout row = new LinearLayout(self);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, cellH);
                    if (r > 0) rlp.topMargin = gap;
                    row.setLayoutParams(rlp);
                    for (int c = 0; c < pcols; c++) {
                        int k = r * pcols + c;
                        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, cellH, 1f);
                        cp.leftMargin = c == 0 ? 0 : gap / 2;
                        cp.rightMargin = c == pcols - 1 ? 0 : gap / 2;
                        if (k < shown.size()) {
                            final ResolveInfo ri = shown.get(k);
                            final String lab = String.valueOf(ri.loadLabel(getPackageManager()));
                            final String pkg = ri.activityInfo.packageName;
                            Button b = appCellBtn(lab, pkg);
                            b.setOnClickListener(new View.OnClickListener() {
                                public void onClick(View v) {
                                    pickActivityFor(idx, lab, pkg);
                                }
                            });
                            row.addView(b, cp);
                        } else {
                            row.addView(new View(self), cp);
                        }
                    }
                    gridBox.addView(row);
                }
            }
        };
        filter.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable e) { refill.run(); }
        });

        LinearLayout root2 = new LinearLayout(this);
        root2.setOrientation(LinearLayout.VERTICAL);
        root2.setPadding(dp(10), dp(8), dp(10), dp(6));
        root2.addView(filter, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        int sh = getResources().getDisplayMetrics().heightPixels;
        root2.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (sh * 0.55)));

        refill.run();
        new AlertDialog.Builder(this).setTitle("选择应用（第三方在前）").setView(root2)
                .setNegativeButton("取消", null).show();
    }


    /** 选中应用后：列出该应用内部可启动的页面供选择。 */
    void pickActivityFor(final int idx, final String appLabel, final String pkg) {
        final List<ActivityInfo> acts = loadAppActivities(pkg);
        if (acts.isEmpty()) { toast("该应用没有可启动页面"); return; }
        if (acts.size() == 1) {
            applyAppChoice(idx, appLabel, pkg, acts.get(0).name);
            return;
        }
        final String[] items = new String[acts.size()];
        for (int i = 0; i < acts.size(); i++) {
            String shortName = acts.get(i).name;
            if (shortName.startsWith(pkg + ".")) shortName = shortName.substring(pkg.length() + 1);
            items[i] = appLabel + " · " + shortName;
        }
        new AlertDialog.Builder(this).setTitle("选择启动页面").setItems(items, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                applyAppChoice(idx, appLabel, pkg, acts.get(w).name);
            }
        }).setNegativeButton("取消", null).show();
    }

    void applyAppChoice(int idx, String appLabel, String pkg, String act) {
        if (idx < 0) {
            Tile t = new Tile();
            t.name = appLabel;
            t.pkg = pkg;
            t.act = act;
            t.autorun = false;
            tiles.add(t);
        } else if (idx < tiles.size()) {
            Tile t = tiles.get(idx);
            t.pkg = pkg;
            t.act = act;
        }
        saveTiles();
        renderTiles();
    }

    List<ActivityInfo> loadAppActivities(String pkg) {
        List<ActivityInfo> out = new ArrayList<ActivityInfo>();
        try {
            Intent main = new Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            main.setPackage(pkg);
            List<ResolveInfo> ris = getPackageManager().queryIntentActivities(main, 0);
            for (int i = 0; i < ris.size(); i++) out.add(ris.get(i).activityInfo);
        } catch (Throwable ignored) {}
        if (out.isEmpty()) {
            try {
                PackageInfo pi = getPackageManager().getPackageInfo(pkg, PackageManager.GET_ACTIVITIES);
                if (pi.activities != null) {
                    for (int i = 0; i < pi.activities.length; i++) {
                        ActivityInfo ai = pi.activities[i];
                        if (ai.exported) out.add(ai);
                    }
                }
            } catch (Throwable ignored) {}
        }
        return out;
    }

    /** 第三方应用在前、系统应用在后；同组按名称排序。 */
    List<ResolveInfo> loadApps() {
        Intent main = new Intent(Intent.ACTION_MAIN, null);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> ris = getPackageManager().queryIntentActivities(main, 0);
        Collections.sort(ris, new Comparator<ResolveInfo>() {
            public int compare(ResolveInfo a, ResolveInfo b) {
                boolean sa = (a.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                boolean sb = (b.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                if (sa != sb) return sa ? 1 : -1;
                return String.valueOf(a.loadLabel(getPackageManager()))
                        .compareToIgnoreCase(String.valueOf(b.loadLabel(getPackageManager())));
            }
        });
        return ris;
    }

    void loadTiles() {
        tiles.clear();
        String raw = sp.getString("tiles", "");
        if (raw == null || raw.length() == 0) {
            Tile a = new Tile();
            a.name = "点播";
            a.pkg = "com.fongmi.android.tv";
            a.act = "com.fongmi.android.tv.ui.activity.HomeActivity";
            Tile b = new Tile();
            b.name = "直播";
            b.pkg = "com.fongmi.android.tv";
            b.act = "com.fongmi.android.tv.ui.activity.LiveActivity";
            tiles.add(a);
            tiles.add(b);
            saveTiles();
            return;
        }
        String[] recs = raw.split("\n");
        for (int i = 0; i < recs.length; i++) {
            String rec = recs[i];
            if (rec.length() == 0) continue;
            String[] f = rec.split("" + (char) 1, -1);
            if (f.length <= 2) continue;
            Tile t = new Tile();
            t.name = f[0];
            t.pkg = f[1];
            t.act = f[2];
            t.autorun = f.length > 3 && "1".equals(f[3]);
            if (t.pkg.length() > 0) tiles.add(t);
        }
    }

    void saveTiles() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tiles.size(); i++) {
            Tile t = tiles.get(i);
            if (sb.length() > 0) sb.append('\n');
            sb.append(t.name == null ? "" : t.name).append((char) 1)
              .append(t.pkg == null ? "" : t.pkg).append((char) 1)
              .append(t.act == null ? "" : t.act).append((char) 1)
              .append(t.autorun ? "1" : "0");
        }
        sp.edit().putString("tiles", sb.toString()).commit();
    }

    /** 应用桌面背景：读私有目录 htwallpaper.jpg，CENTER_CROP 铺满。无图则纯色。 */
    void applyWallpaper() {
        try {
            java.io.File f = new java.io.File(getFilesDir(), "htwallpaper.jpg");
            if (!f.isFile()) {
                root.setBackgroundColor(0xFF0B1220);
                return;
            }
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bmp == null) {
                root.setBackgroundColor(0xFF0B1220);
                return;
            }
            int vw = root.getWidth() > 0 ? root.getWidth() : getResources().getDisplayMetrics().widthPixels;
            int vh = root.getHeight() > 0 ? root.getHeight() : getResources().getDisplayMetrics().heightPixels;
            float scale = Math.max(vw / (float) bmp.getWidth(), vh / (float) bmp.getHeight());
            int bw = Math.max(1, Math.round(bmp.getWidth() * scale));
            int bh = Math.max(1, Math.round(bmp.getHeight() * scale));
            android.graphics.Bitmap scaled = android.graphics.Bitmap.createScaledBitmap(bmp, bw, bh, true);
            android.graphics.drawable.BitmapDrawable bd = new android.graphics.drawable.BitmapDrawable(getResources(), scaled);
            bd.setGravity(android.view.Gravity.CENTER);
            bd.setTileModeXY(android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        root.setBackground(bd);
                        root.invalidate();
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            try { root.setBackgroundColor(0xFF0B1220); } catch (Throwable ignored) {}
        }
    }
}
