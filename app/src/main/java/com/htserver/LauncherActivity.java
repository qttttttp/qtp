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
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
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
        String bg;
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
    /** v55: 10 张卡通背景，随机分配给大图标 */
    static final int[] TILE_BGS = {
            R.drawable.ht_tile_01_lion, R.drawable.ht_tile_02_tiger, R.drawable.ht_tile_03_fox,
            R.drawable.ht_tile_04_panda, R.drawable.ht_tile_05_koala, R.drawable.ht_tile_06_rabbit,
            R.drawable.ht_tile_07_penguin, R.drawable.ht_tile_08_elephant, R.drawable.ht_tile_09_monkey,
            R.drawable.ht_tile_10_cat
    };

    int tileH, tileGap;
    int panelH;
    float downY;
    boolean dragging;
    boolean autoDone = false;
    TextView clockTv, dateTv;
    android.widget.ImageView wallView;
    View headerView;
    Button ctrlBtn, dServerBtn, dCloseBtn;
    public static LauncherActivity inst;
    final List<View> tileBtns = new ArrayList<View>();
    final List<View> drawerCells = new ArrayList<View>();
    // v56: 抽屉分批加载
    List<ResolveInfo> drawerApps = null;      // 全部应用（缓存）
    LinearLayout drawerBox;                     // 抽屉内容容器
    int drawerLoaded = 0;                      // 已加载数量
    static final int DRAWER_PAGE = 20;         // 首批/每批数量
    Runnable drawerMoreRunnable;
    // v64: 网络影视海报（B 站榜单：电影 / 国内电视剧 / 国创动漫）依次做无自定义背景的大图标底图
    static final String[] POSTER_URLS = {
            // v69: 豆瓣影音「最新/热门」接口（Android 4.4+ 可访问；http 会 301 到 https，httpGetBytes 已支持跟跳）
            "https://movie.douban.com/j/search_subjects?type=movie&tag=%E6%9C%80%E6%96%B0&page_limit=8&page_start=0",   // 电影·最新
            "https://movie.douban.com/j/search_subjects?type=tv&tag=%E7%83%AD%E9%97%A8&page_limit=8&page_start=0",        // 剧集·热门
            "https://movie.douban.com/j/search_subjects?type=tv&tag=%E5%9B%BD%E4%BA%A7%E5%89%A7&page_limit=8&page_start=0", // 国产剧
            "https://movie.douban.com/j/search_subjects?type=tv&tag=%E7%BB%BC%E8%89%BA&page_limit=8&page_start=0"        // 综艺
    };
    static final int POSTER_PER_TYPE = 6;
    /** v70: 内置在 res/drawable-nodpi 的 24 张影视海报（缓存文件也没时的最终兜底） */
    static final int[] POSTER_RES = {
            R.drawable.ht_poster_01, R.drawable.ht_poster_02, R.drawable.ht_poster_03, R.drawable.ht_poster_04, R.drawable.ht_poster_05, R.drawable.ht_poster_06, R.drawable.ht_poster_07, R.drawable.ht_poster_08, R.drawable.ht_poster_09, R.drawable.ht_poster_10, R.drawable.ht_poster_11, R.drawable.ht_poster_12, R.drawable.ht_poster_13, R.drawable.ht_poster_14, R.drawable.ht_poster_15, R.drawable.ht_poster_16, R.drawable.ht_poster_17, R.drawable.ht_poster_18, R.drawable.ht_poster_19, R.drawable.ht_poster_20, R.drawable.ht_poster_21, R.drawable.ht_poster_22, R.drawable.ht_poster_23, R.drawable.ht_poster_24
    };
    /** v65: 兜底海报（B 站榜单封面，http 直链）。Android 4.4 的 TLS 握不上 https，接口常抓不到，
     *  用这份静态列表保证首次打开也能显示海报；接口若成功会自动替换。 */
    static final String[] POSTER_FALLBACK = {
            "http://i0.hdslb.com/bfs/bangumi/image/93085867ca23c5f4eab477edc237366f6ff75bef.png",
            "http://i0.hdslb.com/bfs/bangumi/cb8b8cd6b1a962d7093bc8d17eccc3e1cb25c6eb.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/d5394e1ea2463c5410649832e5ff693efc634464.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/9d7edb6aa4afda8f43ff62670fc67d4dddbde27c.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/6f4cce57d98b1c535dac03c43b2e2ed8d9bb3a4b.png",
            "http://i0.hdslb.com/bfs/bangumi/image/35072a11f9f2d2efdf9d2db862ecec9a1a16713f.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/7ce4878dc9764b16133091fb3fba2b296e916f12.png",
            "http://i0.hdslb.com/bfs/bangumi/image/f65a5ef9790a2bbc89a0cb020cfded66eae59206.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/3161756bf4d105af169e65808c67f0ece9e1b3fb.png",
            "http://i0.hdslb.com/bfs/bangumi/a6e75257d568374d417d14514e4559fb1c95f232.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/6d29946be8c6ecb316205ada0007f8e1b2726af5.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/f65a5ef9790a2bbc89a0cb020cfded66eae59206.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/27e81a557f77efb30d72c766d5384a92b8778ab3.png",
            "http://i0.hdslb.com/bfs/bangumi/11ec09caedef13823a4de70cfd3ba94fe7cce071.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/8fc17f13c15a22052c846f3aec5b9ac05b899c88.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/c1e804290132bfb9c80b4980dc97bb3b7c523d0a.png",
            "http://i0.hdslb.com/bfs/bangumi/image/8a09c93172fe8571cc170d8b5859fa89ac9a2d6a.jpg",
            "http://i0.hdslb.com/bfs/bangumi/55613eaaff2229e179e022e59919c73619784a88.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/dba0095c2ccf48ee294f7cbe1d33a8a395683b38.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/5e3b33a387436f4a8b99c4e463b75b3d33bb0137.png",
            "http://i0.hdslb.com/bfs/bangumi/image/d2e904e004df8ae8d2cfc0b24fde0894ca72244c.png",
            "http://i0.hdslb.com/bfs/bangumi/54806ca670379c9a3b85683712534bc4a3575de6.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/2d0aa02d85376775b95e8bfc0337304e1429a144.png",
            "http://i0.hdslb.com/bfs/bangumi/image/3ed6e14173584b7b6b630a5a91e5c06d78a0027d.png",
            "http://i0.hdslb.com/bfs/bangumi/image/0b301b83948eef01178aa2cd309055198dd99fdc.png",
            "http://i0.hdslb.com/bfs/bangumi/d481bdcdeec5c9da98c6205d0773c73c3a732cf9.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/ab2994c0c74a2227b1ab16189bc4d9cb9beb9434.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/e214662f1eb565cffcc0341c73557972212d86fc.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/15e0c0bb80e94a5c441a8802456dcb99740727a2.png",
            "http://i0.hdslb.com/bfs/bangumi/31fde6de968495f47b3bc99a4fc6a7b4e5f99f81.jpg",
            "http://i0.hdslb.com/bfs/bangumi/image/7f2b308db3d98f1791b24a9efa9636a5042d8125.png",
            "http://i0.hdslb.com/bfs/bangumi/image/8ab37bbb3951d6f49f78b7015f8ee5e7cc6747e7.jpg"
    };
    final List<String> posterFiles = new ArrayList<String>();
    volatile boolean posterLoading = false;
    Thread posterThread;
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
        inst = this;
        enterImmersive();
        sp = getSharedPreferences("ht_launcher", MODE_PRIVATE);
        tileH = dp(200); // v41 marks: 大图标增高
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
        // v65: 桌面版（LAUNCHER 入口被改到本 Activity）启动时必须顺带拉起 ht-server 服务
        try {
            Prefs.setUserStopped(this, false);
            if (HtService.get() == null) HtService.start(this);
        } catch (Throwable ignored) {}
        // v70: 必须在 buildUi()（内部会 renderTiles）之前载入海报缓存，否则首屏取不到影视底图
        loadPosterCache();
        buildUi();
        installImmersiveWatch();
        enterImmersive();
        ensurePosters();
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

    public static boolean isAlive() { return inst != null; }
    public static void closeDesk() { try { if (inst != null) inst.finish(); } catch (Throwable ignored) {} }

    @Override
    protected void onDestroy() {
        if (inst == this) inst = null;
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
        // v40: 壁纸用全屏 ImageView(CENTER_CROP) 铺在底层，随控件尺寸自动铺满，避免底部露出大片底色
        wallView = new android.widget.ImageView(this);
        wallView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        wallView.setBackgroundColor(0x00000000);
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        root.addView(wallView, wlp);
        applyWallpaper();

        scroll = new ScrollView(this);
        scroll.setBackgroundColor(0x00000000);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(28), dp(30), dp(28), dp(56));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.CENTER);
        header.setPadding(0, 0, 0, dp(18));
        headerView = header;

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
        grid.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL); // v41: 底部居中
        content.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        scroll.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        updateClock();

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        root.addView(scroll, slp);

        // 右上角圆形控制按钮（参考 OneTV controlButton）
        Button ctrl = new Button(this);
        ctrlBtn = ctrl;
        ctrl.setText("≡");
        ctrl.setTextColor(0xFFFFFFFF);
        ctrl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        ctrl.setAllCaps(false);
        ctrl.setPadding(0, 0, 0, 0);
        ctrl.setFocusable(true);
        ctrl.setFocusableInTouchMode(true);
        StateListDrawable cbg = new StateListDrawable();
        GradientDrawable cbgF = new GradientDrawable();
        cbgF.setShape(GradientDrawable.OVAL);
        cbgF.setColor(0xFF3B82F6);
        GradientDrawable cbgN = new GradientDrawable();
        cbgN.setShape(GradientDrawable.OVAL);
        cbgN.setColor(0xFF1F2937);
        cbg.addState(new int[]{android.R.attr.state_focused}, cbgF);
        cbg.addState(new int[]{android.R.attr.state_pressed}, cbgF);
        cbg.addState(new int[]{}, cbgN);
        ctrl.setBackgroundDrawable(cbg);
        ctrl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showControlMenu(); }
        });
        fastTouch(ctrl);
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
        dHead.addView(dTitle);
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
        // v56: 抽屉滚动到接近底部 → 立即加载下一批
        try {
            if (drawer != null && drawer.getVisibility() == View.VISIBLE && drawerScroll != null
                    && drawerApps != null && drawerLoaded < drawerApps.size()) {
                int max = drawerScroll.getChildCount() > 0
                        ? Math.max(0, drawerScroll.getChildAt(0).getHeight() - drawerScroll.getHeight()) : 0;
                if (drawerScroll.getScrollY() >= max - dp(300)) scheduleDrawerMore(0);
            }
        } catch (Throwable ignored) {}

        boolean drawerOpen = drawer != null && drawer.getVisibility() == View.VISIBLE;
        if (a == MotionEvent.ACTION_DOWN) {
            downY = e.getY();
            dragging = false;
        } else if (a == MotionEvent.ACTION_MOVE) {
            float dy = e.getY() - downY;
            if (dy < -dp(70) || dy > dp(70)) dragging = true;
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            float dy = downY - e.getY();   // 正数=向上滑，负数=向下滑
            boolean upSwipe = dragging && dy > dp(110);
            boolean downSwipe = dragging && dy < -dp(110);
            if (upSwipe) {
                if (!drawerOpen) {
                    openDrawer();
                } else if (drawerScroll != null && drawerScroll.getScrollY() <= 2) {
                    closeDrawer();
                }
            } else if (downSwipe) {
                // 抽屉内、列表已在顶部时向下滑 => 关闭抽屉
                if (drawerOpen && drawerScroll != null && drawerScroll.getScrollY() <= 2) {
                    closeDrawer();
                }
            }
            dragging = false;
        }
        return super.dispatchTouchEvent(e);
    }

    /** 遥控器方向键：按几何位置在可操作控件之间移焦点；确认键=click。 */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        int kc = e.getKeyCode();
        boolean isDpad = kc == android.view.KeyEvent.KEYCODE_DPAD_UP
                || kc == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                || kc == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                || kc == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                || kc == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                || kc == android.view.KeyEvent.KEYCODE_ENTER;
        if (kc == android.view.KeyEvent.KEYCODE_MENU
                && e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            try { if (handleMenuKey()) return true; } catch (Throwable ignored) {}
        }
        if (!isDpad) return super.dispatchKeyEvent(e);
        if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            View cf = getCurrentFocus();
            if (cf instanceof EditText) return super.dispatchKeyEvent(e);
            try { if (moveFocusByKey(kc)) return true; } catch (Throwable ignored) {}
        }
        return super.dispatchKeyEvent(e);
    }

    /** 遥控器菜单键：作用于当前获焦图标，等同长按。 */
    boolean handleMenuKey() {
        View cf = getCurrentFocus();
        if (cf == null) return false;
        if (cf == ctrlBtn) { showControlMenu(); return true; }
        if (drawer != null && drawer.getVisibility() == View.VISIBLE) {
            if (cf == dServerBtn || cf == dCloseBtn) return false;
            for (int i = 0; i < drawerCells.size(); i++) {
                if (drawerCells.get(i) == cf) { cf.performLongClick(); return true; }
            }
            return false;
        }
        for (int i = 0; i < tileBtns.size(); i++) {
            if (tileBtns.get(i) == cf) {
                if (i < tiles.size()) { tileMenu(i); return true; }
                pickAppFor(-1);
                return true;
            }
        }
        return false;
    }

    boolean inDrawerCells(View v) {
        if (v == null) return false;
        for (int i = 0; i < drawerCells.size(); i++) if (drawerCells.get(i) == v) return true;
        return false;
    }

    boolean moveFocusByKey(int kc) {
        boolean drawerOpen = drawer != null && drawer.getVisibility() == View.VISIBLE;
        View cf = getCurrentFocus();
        List<View> vis = new ArrayList<View>();
        if (drawerOpen) {
            boolean cellNav = inDrawerCells(cf);
            if (!(cellNav && kc == android.view.KeyEvent.KEYCODE_DPAD_UP)) {
                if (dServerBtn != null && dServerBtn.isShown()) vis.add(dServerBtn);
                if (dCloseBtn != null && dCloseBtn.isShown()) vis.add(dCloseBtn);
            }
            for (int i = 0; i < drawerCells.size(); i++) {
                View v = drawerCells.get(i);
                if (v.getVisibility() == View.VISIBLE && v.isShown()) vis.add(v);
            }
        } else {
            if (ctrlBtn != null && ctrlBtn.isShown()) vis.add(ctrlBtn);
            for (int i = 0; i < tileBtns.size(); i++) {
                View v = tileBtns.get(i);
                if (v.getVisibility() == View.VISIBLE && v.isShown()) vis.add(v);
            }
        }
        if (vis.size() == 0) return false;
        int wi = -1;
        for (int i = 0; i < vis.size(); i++) if (vis.get(i) == cf) { wi = i; break; }
        if (kc == android.view.KeyEvent.KEYCODE_DPAD_CENTER || kc == android.view.KeyEvent.KEYCODE_ENTER) {
            if (wi < 0) {
                if (drawerOpen && drawerCells.size() > 0) drawerCells.get(0).requestFocus();
                else if (!drawerOpen && tileBtns.size() > 0) tileBtns.get(0).requestFocus();
                return true;
            }
            vis.get(wi).performClick();
            return true;
        }
        if (wi < 0) {
            View t = null;
            if (drawerOpen && drawerCells.size() > 0) t = drawerCells.get(0);
            else if (!drawerOpen && tileBtns.size() > 0) t = tileBtns.get(0);
            if (t != null) { t.requestFocus(); showFocused(drawerOpen, t); }
            return true;
        }
        View cur = vis.get(wi);
        int[] cl = new int[2]; cur.getLocationOnScreen(cl);
        int ccx = cl[0] + cur.getWidth() / 2;
        int ccy = cl[1] + cur.getHeight() / 2;
        int best = -1;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < vis.size(); i++) {
            if (i == wi) continue;
            View b = vis.get(i);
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
        if (best < 0) {
            if (drawerOpen) {
                if (kc == android.view.KeyEvent.KEYCODE_DPAD_UP) {
                    if (drawerScroll != null && drawerScroll.getScrollY() <= 0) closeDrawer();
                    else if (drawerScroll != null) drawerScroll.scrollTo(0, Math.max(0, drawerScroll.getScrollY() - dp(140)));
                    return true;
                }
                if (kc == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (drawerScroll != null) drawerScroll.scrollTo(0, drawerScroll.getScrollY() + dp(140));
                    return true;
                }
                return true;
            }
            if (kc == android.view.KeyEvent.KEYCODE_DPAD_UP && ctrlBtn != null) {
                ctrlBtn.requestFocus();
                return true;
            }
            if (kc == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                // 在 ctrl 上按下 → 回到第一格
                if (cf == ctrlBtn && tileBtns.size() > 0) {
                    tileBtns.get(0).requestFocus();
                    return true;
                }
                int ti = -1;
                for (int i = 0; i < tileBtns.size(); i++) {
                    if (tileBtns.get(i) == cf) { ti = i; break; }
                }
                int rows = (tileBtns.size() + cols - 1) / cols;
                if (ti >= 0 && rows > 0 && ti / cols == rows - 1) {
                    openDrawer();
                    return true;
                }
            }
            return true;
        }
        View target = vis.get(best);
        target.requestFocus();
        showFocused(drawerOpen, target);
        return true;
    }

    void showFocused(boolean drawerOpen, View target) {
        try {
            if (drawerOpen && drawerScroll != null) scrollToShow(drawerScroll, target, 24);
            else if (scroll != null) scrollToShow(scroll, target, 40);
        } catch (Throwable ignored) {}
        try {
            if (!drawerOpen && target != null) {
                android.widget.HorizontalScrollView hs = findHScroll(target);
                if (hs != null) {
                    int[] l = new int[2]; target.getLocationOnScreen(l);
                    int[] hl = new int[2]; hs.getLocationOnScreen(hl);
                    int left = l[0] - hl[0] + hs.getScrollX();
                    int right = left + target.getWidth();
                    int vw = hs.getWidth();
                    if (left < hs.getScrollX()) hs.scrollTo(left, 0);
                    else if (right > hs.getScrollX() + vw) hs.scrollTo(right - vw, 0);
                }
            }
        } catch (Throwable ignored) {}
    }

    void scrollToShow(ScrollView sc, View target, int marginDp) {
        int top = 0;
        View c = target;
        while (c != null && c != sc) {
            top += c.getTop();
            android.view.ViewParent pp = c.getParent();
            c = (pp instanceof View) ? (View) pp : null;
        }
        int m = dp(marginDp);
        int vh = sc.getHeight();
        int want = sc.getScrollY();
        if (top - m < want) want = top - m;
        if (top + target.getHeight() + m > want + vh) want = top + target.getHeight() + m - vh;
        if (want < 0) want = 0;
        sc.scrollTo(0, want);
    }

    /** 触摸单击立即触发（避免 focusableInTouchMode 首击只吃焦点），长按/拖动仍走原逻辑。 */
    void fastTouch(final View v) {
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
                        android.widget.HorizontalScrollView hs = findHScroll(view);
                        if (hs != null) {
                            int dx = (int) (downX - e.getX());
                            if (dx != 0) hs.scrollBy(dx, 0);
                        } else if (sc != null) {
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

    android.widget.ScrollView findScroll(View v) {
        android.view.ViewParent p = v.getParent();
        while (p != null) {
            if (p instanceof android.widget.ScrollView) return (android.widget.ScrollView) p;
            p = p.getParent();
        }
        return null;
    }

    /** v55: 单行大图标若超过 5 个装在 HorizontalScrollView 里，横向拖动要滚它 */
    android.widget.HorizontalScrollView findHScroll(View v) {
        android.view.ViewParent p = v.getParent();
        while (p != null) {
            if (p instanceof android.widget.HorizontalScrollView) return (android.widget.HorizontalScrollView) p;
            p = p.getParent();
        }
        return null;
    }

    void renderTiles() {
        // v55: 主页大图标只占一行，最多 5 列，列宽随屏幕宽度自适应；超过 5 个可横向滑动
        try {
            int sh0 = getResources().getDisplayMetrics().heightPixels;
            int hh = (headerView != null && headerView.getHeight() > 0) ? headerView.getHeight() : dp(190);
            grid.setMinimumHeight(Math.max(dp(200), sh0 - hh - dp(56) - dp(30)));
        } catch (Throwable ignored) {}
        grid.removeAllViews();
        tileBtns.clear();
        List<View> all = new ArrayList<View>();
        for (int i = 0; i < tiles.size(); i++) {
            final int idx = i;
            Tile t = tiles.get(i);
            View b = tileBtn(t);
            b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { launchTile(idx); } });
            b.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) { tileMenu(idx); return true; }
            });
            all.add(b);
            tileBtns.add(b);
        }
        if (tiles.isEmpty()) {
            Button add = plainTileBtn("＋", true, 30);
            add.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { pickAppFor(-1); }
            });
            all.add(add);
            tileBtns.add(add);
        }

        int n = all.size();
        if (n == 0) return;
        int avail = getResources().getDisplayMetrics().widthPixels;
        try { if (root != null && root.getWidth() > 0) avail = root.getWidth(); } catch (Throwable ignored) {}
        avail -= dp(28) * 2;
        final int maxCols = 5;
        int showCols = Math.min(n, maxCols);
        if (showCols < 1) showCols = 1;
        cols = showCols;
        int gap = tileGap;
        // v57: 宽度固定按 5 列铺满（不满 5 个时每格仍为 5 列宽度）
        int cellW = (avail - gap * (maxCols - 1)) / maxCols;
        if (cellW < dp(64)) cellW = dp(64);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL | Gravity.CENTER_HORIZONTAL);
        for (int c = 0; c < n; c++) {
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(cellW, tileH);
            cp.leftMargin = c == 0 ? 0 : gap / 2;
            cp.rightMargin = c == n - 1 ? 0 : gap / 2;
            row.addView(all.get(c), cp);
        }
        if (n <= maxCols) {
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, tileH);
            grid.addView(row, rlp);
        } else {
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(row, new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, tileH));
            grid.addView(hs, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, tileH));
        }
        if (n > 0) all.get(0).requestFocus();
    }

    /** v55: 按包名/名称稳定地挑一张卡通背景（同一图标每次渲染都一样）。 */
    int tileBgIndex(Tile t) {
        String key = (t.pkg == null ? "" : t.pkg) + "|" + (t.name == null ? "" : t.name);
        int h = key.hashCode();
        int n = TILE_BGS.length;
        return (h % n + n) % n;
    }

    /** v55: 大图标 —— 卡通背景铺满，应用图标缩小放左下角，名称靠下居中；获焦蓝色高亮框。 */
    View tileBtn(Tile t) {
        RoundedBox box = new RoundedBox(this, 10f);
        box.setFocusable(true);
        box.setFocusableInTouchMode(true);
        box.setClickable(true);
        box.setLongClickable(true);
        // v70: 背景透明（发光由 RoundedBox 自己在内容外沿画，避免两层叠加）
        box.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));

        android.widget.ImageView bgv = new android.widget.ImageView(this);
        bgv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        boolean bgSet = false;
        if (t.bg != null && t.bg.length() > 0) {
            try {
                android.graphics.drawable.Drawable d = android.graphics.drawable.Drawable.createFromPath(t.bg);
                if (d != null) { bgv.setImageDrawable(d); bgSet = true; }
            } catch (Throwable ignored) {}
        }
        if (!bgSet) {
            // v70: 自定义背景 -> 网络缓存海报 -> 内置 drawable 海报 -> 动物卡通
            int slot = tiles.indexOf(t) >= 0 ? tiles.indexOf(t) : tileBgIndex(t);
            String pp = null;
            try { pp = posterFor(slot); } catch (Throwable ignored) {}
            if (pp != null) {
                try {
                    android.graphics.drawable.Drawable d2 = android.graphics.drawable.Drawable.createFromPath(pp);
                    if (d2 != null) { bgv.setImageDrawable(d2); bgSet = true; }
                } catch (Throwable ignored) {}
            }
            if (!bgSet && POSTER_RES.length > 0) {
                try {
                    bgv.setImageResource(POSTER_RES[Math.abs(slot) % POSTER_RES.length]);
                    bgSet = true;
                } catch (Throwable ignored) {}
            }
            if (!bgSet) bgv.setImageResource(TILE_BGS[tileBgIndex(t)]);
        }
        box.addView(bgv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        if (t.pkg != null && t.pkg.length() > 0) {
            try {
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageDrawable(getPackageManager().getApplicationIcon(t.pkg));
                iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                // v58: 应用图标再缩为 1/4（34dp -> 9dp）
                FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(9), dp(9));
                ilp.gravity = Gravity.BOTTOM | Gravity.START;
                ilp.leftMargin = dp(12);
                ilp.bottomMargin = dp(10);
                box.addView(iv, ilp);
            } catch (Throwable ignored) {}
        }

        // v68: 名称区底部遮罩 —— 中间深、向左右两边渐隐的半透明渐变，保证文字可读
        View scrim = new View(this);
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x00000000, 0x99000000, 0xCC000000, 0x99000000, 0x00000000});
        scrim.setBackgroundDrawable(gd);
        FrameLayout.LayoutParams slp2 = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(46));
        slp2.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        box.addView(scrim, slp2);

        TextView tv = new TextView(this);
        tv.setText(t.name == null ? "" : t.name);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tv.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setShadowLayer(6f, 0f, 2f, 0xCC000000);
        // v58: 名称上移一行，位于应用图标上方
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(28));
        tlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tlp.bottomMargin = dp(24);
        tlp.leftMargin = dp(8);
        tlp.rightMargin = dp(8);
        box.addView(tv, tlp);

        fastTouch(box);
        return box;
    }

    /** v62: 大图标背景：始终透明（选中不变色）；选中/按下的边框阴影由 RoundedBox 自己画。 */
    android.graphics.drawable.Drawable tileBgState() {
        return new android.graphics.drawable.ColorDrawable(0x00000000);
    }

    /** v62: 圆角容器 —— 裁剪子视图四角（圆角大图标）+ 选中时画边框阴影（不改底色）。 */
    /** v67: 圆角容器 —— 只负责把子视图（卡通/海报底图 + 图标 + 名称）裁成圆角；
     *  选中发光阴影已改由背景 GlowDrawable（glowBg）绘制，这里不再自行画光。 */
    /** v69: 圆角容器 —— 裁剪四角圆角 + 焦点时在圆角内部画「向内渐淡」的发光阴影（靠圆角自动过渡，不再被外框直线裁断）。 */
    /** v70: 圆角容器 —— 内容裁成圆角并四周留出光晕边距；焦点/按下时从圆角边缘向外画「雾状」光晕。 */
    static class RoundedBox extends FrameLayout {
        final float radius;
        final float d;
        final Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF rf = new RectF();
        final Path path = new Path();
        final int pad;

        RoundedBox(android.content.Context c, float radiusDp) {
            super(c);
            d = getResources().getDisplayMetrics().density;
            radius = radiusDp * d;
            pad = Math.round(d * 8f);   // 外留给光晕扩散的宽度
            setPadding(pad, pad, pad, pad);
            gp.setStyle(Paint.Style.STROKE);
            setWillNotDraw(false);
            try { setLayerType(View.LAYER_TYPE_SOFTWARE, null); } catch (Throwable ignored) {}
        }

        @Override
        public void setPressed(boolean pressed) {
            super.setPressed(pressed);
            invalidate();
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) { super.dispatchDraw(canvas); return; }

            // 内容区 = 去掉 padding 的矩形
            float l = pad, t = pad, r = w - pad, bb = h - pad;
            if (r <= l || bb <= t) { super.dispatchDraw(canvas); return; }

            path.reset();
            path.addRoundRect(new RectF(l, t, r, bb), radius, radius, Path.Direction.CW);

            // 1) 内容（子视图已按 padding 布局，直接裁圆角绘制）
            canvas.save();
            canvas.clipPath(path);
            super.dispatchDraw(canvas);
            canvas.restore();

            // 2) 雾状外发光：从圆角边缘逐层向外扩散，越往外越淡、越模糊
            if (isFocused() || isPressed()) {
                int layers = 8;
                float padF = pad;
                for (int k = layers; k >= 1; k--) {
                    float grow = padF * k / layers;                 // 外扩距离（逐层变大）
                    float alpha = 70f * (float) Math.pow(0.70, k);   // 指数衰减 → 雾感
                    gp.setStrokeWidth(d * (2.0f + k * 1.5f));
                    gp.setColor((((int) Math.max(3, alpha)) << 24) | 0x3B82F6);
                    gp.setShadowLayer(d * (3.5f + k * 1.8f), 0f, 0f,
                            (((int) Math.max(5, alpha * 1.6f)) << 24) | 0x3B82F6);
                    rf.set(l - grow, t - grow, r + grow, bb + grow);
                    float rr = radius + grow * 0.85f;
                    canvas.drawRoundRect(rf, rr, rr, gp);
                }
                gp.clearShadowLayer();
            }
        }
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
        // v41 marks: 未选中背景透明（露出壁纸），获焦/按下才显示蓝底
        b.setShadowLayer(6f, 0f, 2f, 0xCC000000);
        b.setBackgroundDrawable(tileBg(accent));
        fastTouch(b);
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
        fastTouch(b);
        return b;
    }

    /** v66: 沙发桌面式发光阴影背景（所有按钮/格子统一用这个）。radius 传 px。 */
    StateListDrawable glowBg(int normal, int glowColor, int radiusPx) {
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

    StateListDrawable roundBg(int normal, int focus, int r) {
        return glowBg(normal, focus, r);
    }

    GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        return g;
    }

    StateListDrawable tileBg(boolean accent) {
        int glow = accent ? 0xFF14B8A6 : 0xFF3B82F6;
        int fill = accent ? 0x330EA5A4 : 0x330B1220;
        return glowBg(fill, glow, dp(12));
    }

    void applyTileBg(Button b, String path) {
        try {
            Drawable img = Drawable.createFromPath(path);
            if (img == null) return;
            StateListDrawable sd = new StateListDrawable();
            GradientDrawable focusOverlay = new GradientDrawable();
            focusOverlay.setColor(0x663B82F6);
            focusOverlay.setCornerRadius(dp(18));
            android.graphics.drawable.LayerDrawable ldF =
                    new android.graphics.drawable.LayerDrawable(new Drawable[]{img, focusOverlay});
            sd.addState(new int[]{android.R.attr.state_focused}, ldF);
            sd.addState(new int[]{android.R.attr.state_pressed}, ldF);
            android.graphics.drawable.LayerDrawable ldN =
                    new android.graphics.drawable.LayerDrawable(new Drawable[]{img});
            sd.addState(new int[]{}, ldN);
            b.setBackgroundDrawable(sd);
        } catch (Throwable ignored) {}
    }


    // ------------------------------------------------------------ 控制菜单

    void showControlMenu() {
        final String[] items = {"ht-server 面板", "全部应用", "新增桌面按钮", "重新加载桌面",
                "网络设置（原生）", "信号源", "打开安卓原生设置"};
        new AlertDialog.Builder(this).setTitle("ht 桌面").setItems(items, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) startActivity(new Intent(LauncherActivity.this, PanelActivity.class));
                else if (w == 1) openDrawer();
                else if (w == 2) pickAppFor(-1);
                else if (w == 3) renderTiles();
                else if (w == 4) openNativeWifi();
                else if (w == 5) openInputSource();
                else openNativeSettings();
            }
        }).setNegativeButton("取消", null).show();
    }

    /** 启显式组件（存在才启动），成功返回 true。 */
    boolean tryComp(String pkg, String cls) {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName(pkg, cls));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Throwable t) { return false; }
    }

    /** 打开 AOSP 原生设置（com.android.settings / compose tv settings），不用厂改设置走兜底。 */
    void openNativeSettings() {
        if (tryComp("com.android.settings", "com.android.settings.Settings")) return;
        if (tryComp("com.android.tv.settings", "com.android.tv.settings.MainSettings")) return;
        if (tryComp("com.android.tv.settings", "com.android.tv.settings.settings.MainSettings")) return;
        if (tryComp("com.android.settings", "com.android.settings.SubSettings")) return;
        toast("本机未安装原生设置(com.android.settings)，已回退系统设置");
        openSys(android.provider.Settings.ACTION_SETTINGS, "系统设置");
    }

    /** 原生 WiFi 设置页；找不到再回退 ACTION_WIFI_SETTINGS。 */
    void openNativeWifi() {
        if (tryComp("com.android.settings", "com.android.settings.wifi.WifiSettings")) return;
        if (tryComp("com.android.tv.settings", "com.android.tv.settings.network.NetworkActivity")) return;
        if (tryComp("com.android.tv.settings", "com.android.tv.settings.network.NetworkListActivity")) return;
        openSys(android.provider.Settings.ACTION_WIFI_SETTINGS, "网络设置");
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
        if (tryComp("com.android.tv.settings", "com.android.tv.settings.inputs.InputsActivity")) return;
        if (tryComp("com.android.tv.settings", "com.android.tv.settings.device.input.InputsActivity")) return;
        String[] acts = {"android.settings.TV_INPUT_SETTINGS", "com.android.tv.settings.INPUTS", "android.intent.action.INPUT_SOURCE"};
        for (int k = 0; k < acts.length; k++) {
            try {
                Intent i = new Intent(acts[k]);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (Throwable ignored) {}
        }
        openNativeSettings();
    }

    // ------------------------------------------------------------ 抽屉

    void openDrawer() {
        if (drawer == null) return;
        drawer.setVisibility(View.VISIBLE);
        drawer.bringToFront();
        try { if (drawerScroll != null) drawerScroll.scrollTo(0, 0); } catch (Throwable ignored) {}

        // v56: 打开时不一次性加载全部应用；先用缓存/首批 20 个立刻显示，其余后台分批加
        if (drawerBox == null) {
            drawerBox = new LinearLayout(this);
            drawerBox.setOrientation(LinearLayout.VERTICAL);
            drawerBox.setPadding(0, dp(12), 0, dp(24));
            drawerScroll.removeAllViews();
            drawerScroll.addView(drawerBox);
            drawerLoaded = 0;
        }
        if (drawerLoaded == 0) {
            // 第一页立即渲染（只取 20 个），保证抽屉秒开
            List<ResolveInfo> ris = drawerApps;
            if (ris == null) {
                ris = loadApps();
                drawerApps = ris;
            }
            appendDrawerPage(DRAWER_PAGE);
        }
        drawer.post(new Runnable() { public void run() {
            try {
                if (drawerCells.size() > 0) drawerCells.get(0).requestFocus();
                else if (dCloseBtn != null) dCloseBtn.requestFocus();
            } catch (Throwable ignored) {}
        } });
        scheduleDrawerMore(180);
    }

    /** v56: 后台分批追加应用格（每批 DRAWER_PAGE 个，批间让步，避免主线程卡顿） */
    void scheduleDrawerMore(long delay) {
        if (drawerMoreRunnable != null) ui.removeCallbacks(drawerMoreRunnable);
        drawerMoreRunnable = new Runnable() {
            public void run() {
                if (drawerApps == null) return;
                if (drawerLoaded >= drawerApps.size()) return;
                appendDrawerPage(DRAWER_PAGE);
                if (drawerLoaded < drawerApps.size()) scheduleDrawerMore(60);
            }
        };
        ui.postDelayed(drawerMoreRunnable, delay);
    }

    /** v56: 向 drawerBox 追加一页应用格。 */
    void appendDrawerPage(int count) {
        if (drawerApps == null || drawerBox == null) return;
        int total = drawerApps.size();
        if (drawerLoaded >= total) return;
        int end = Math.min(drawerLoaded + count, total);
        int dcols = 5;
        int cellH = dp(110);
        int gap = dp(12);
        // 找到/新建当前行（每满 5 个换行
        int start = drawerLoaded;
        int k = start;
        while (k < end) {
            // 行从 k 开始
            int rowStart = k;
            LinearLayout row = null;
            // 若 drawerBox 已有未满的行（上面的块已处理），这里总是新建完整行
            row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, cellH);
            if (drawerBox.getChildCount() > 0) rlp.topMargin = gap;
            row.setLayoutParams(rlp);
            int used = 0;
            for (int c = 0; c < dcols; c++) {
                int idx = rowStart + c;
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, cellH, 1f);
                cp.leftMargin = c == 0 ? 0 : gap / 2;
                cp.rightMargin = c == dcols - 1 ? 0 : gap / 2;
                if (idx < end) {
                    ResolveInfo ri = drawerApps.get(idx);
                    final String label = String.valueOf(ri.loadLabel(getPackageManager()));
                    final String pkg = ri.activityInfo.packageName;
                    final String act = ri.activityInfo.name;
                    Button b = appCellBtn(label, pkg);
                    b.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { launchPkg(pkg, act); }
                    });
                    b.setOnLongClickListener(new View.OnLongClickListener() {
                        public boolean onLongClick(View v) { drawerAppMenu(label, pkg, act); return true; }
                    });
                    drawerCells.add(b);
                    row.addView(b, cp);
                    used++;
                } else {
                    row.addView(new View(this), cp);
                }
            }
            drawerBox.addView(row);
            k += dcols;
            if (k > end) break;
        }
        drawerLoaded = end;
    }

    /** v56: 应用列表变化（卸载/安装）后清掉抽屉缓存，下次打开重新分批加载 */
    void invalidateDrawer() {
        drawerApps = null;
        drawerLoaded = 0;
        drawerBox = null;
        drawerCells.clear();
        if (drawerScroll != null) drawerScroll.removeAllViews();
    }

    void closeDrawer() {
        if (drawer != null) drawer.setVisibility(View.GONE);
        try { if (tileBtns.size() > 0) tileBtns.get(0).requestFocus(); } catch (Throwable ignored) {}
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
        b.setShadowLayer(5f, 0f, 2f, 0xCC000000);
        b.setBackgroundDrawable(roundBg(0x00000000, 0xFF3B82F6, dp(12)));
        fastTouch(b);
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
                "修改背景图（当前：" + (t.bg == null || t.bg.length() == 0 ? "无" : "已设") + "）",
                "桌面启动时运行：" + (t.autorun ? "开" : "关"),
                "删除这个按钮",
                "网络背景图（输入图片网址）"
        };
        new AlertDialog.Builder(this).setTitle("按钮菜单").setItems(items, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) renameTile(idx);
                else if (w == 1) pickAppFor(idx);
                else if (w == 2) pickTileBg(idx);
                else if (w == 3) { t.autorun = !t.autorun; saveTiles(); toast("桌面启动时运行：" + (t.autorun ? "开" : "关")); }
                else if (w == 4) { tiles.remove(idx); saveTiles(); renderTiles(); }
                else if (w == 5) { pickTileBgUrl(idx); }
            }
        }).setNegativeButton("取消", null).show();
    }

    /** v63: 网络背景图 —— 输入图片直链，下载到私有目录作为该大图标背景（离线可复用）。 */
    void pickTileBgUrl(final int idx) {
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("https://example.com/poster.jpg");
        enableEditOnClick(et);
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle("网络背景图网址").setView(et)
                .setPositiveButton("下载并设置", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String u = et.getText().toString().trim();
                        if (u.length() == 0) return;
                        if (!(u.startsWith("http://") || u.startsWith("https://"))) u = "http://" + u;
                        downloadTileBg(idx, u);
                    }
                }).setNegativeButton("取消", null).show();
        hideImeUntilClick(dlg);
    }

    void downloadTileBg(final int idx, final String url) {
        toast("开始下载背景图…");
        new Thread(new Runnable() { public void run() {
            try {
                java.net.URL u = new java.net.URL(url);
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) u.openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(15000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "Mozilla/5.0");
                int code = c.getResponseCode();
                if (code / 100 != 2) throw new java.io.IOException("HTTP " + code);
                java.io.File dst = new java.io.File(getFilesDir(),
                        "tile_net_" + idx + "_" + System.currentTimeMillis() + ".img");
                java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
                java.io.InputStream in = c.getInputStream();
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                    if (total > 8 * 1024 * 1024) break;
                }
                in.close(); out.flush(); out.close();
                if (total < 200) throw new java.io.IOException("文件太小");
                if (idx >= 0 && idx < tiles.size()) {
                    tiles.get(idx).bg = dst.getAbsolutePath();
                    saveTiles();
                }
                runOnUiThread(new Runnable() { public void run() {
                    renderTiles();
                    toast("网络背景图已设置");
                } });
            } catch (final Throwable t) {
                runOnUiThread(new Runnable() { public void run() { toast("下载失败：" + t); } });
            }
        } }).start();
    }

    void renameTile(final int idx) {
        final Tile t = tiles.get(idx);
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setText(t.name == null ? "" : t.name);
        enableEditOnClick(et);
        AlertDialog rdlg = new AlertDialog.Builder(this).setTitle("修改按钮名称").setView(et)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String s = et.getText().toString().trim();
                        if (s.length() > 0) t.name = s;
                        saveTiles();
                        renderTiles();
                    }
                })
                .setNegativeButton("取消", null).show();
        hideImeUntilClick(rdlg);
    }

    /** 输入框初始不给输入法焦点；点击后才聚焦并弹输入法。 */
    void enableEditOnClick(final EditText et) {
        // v41 marks: 保留 focusable，遥控器可选中；获焦时不自动弹键盘，点击或按确认键才弹
        et.setClickable(true);
        et.setFocusable(true);
        et.setFocusableInTouchMode(true);
        et.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { focusAndIme(et); }
        });
        et.setOnKeyListener(new View.OnKeyListener() {
            public boolean onKey(View v, int kc, android.view.KeyEvent e) {
                if (e.getAction() == android.view.KeyEvent.ACTION_DOWN
                        && (kc == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                        || kc == android.view.KeyEvent.KEYCODE_ENTER)) {
                    focusAndIme(et);
                    return true;
                }
                return false;
            }
        });
        et.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (has) {
                    try {
                        android.view.inputmethod.InputMethodManager imm =
                                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                        if (imm != null) imm.hideSoftInputFromWindow(et.getWindowToken(), 0);
                    } catch (Throwable ignored) {}
                }
            }
        });
    }

    void focusAndIme(final EditText et) {
        try {
            et.requestFocus();
            et.setSelection(et.getText().length());
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(et, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        } catch (Throwable ignored) {}
    }

    /** 弹窗出现时不自动弹出输入法。 */
    void hideImeUntilClick(final AlertDialog dlg) {
        try {
            if (dlg != null && dlg.getWindow() != null) {
                dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            }
        } catch (Throwable ignored) {}
        try {
            if (dlg != null) {
                dlg.setOnShowListener(new DialogInterface.OnShowListener() {
                    public void onShow(DialogInterface d) {
                        try {
                            View cf = dlg.getCurrentFocus();
                            if (cf instanceof EditText) cf.clearFocus();
                        } catch (Throwable ignored) {}
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    void pickTileBg(final int idx) {
        if (idx < 0 || idx >= tiles.size()) return;
        browseBg(idx, android.os.Environment.getExternalStorageDirectory());
    }

    void browseBg(final int idx, final java.io.File dir) {
        if (dir == null || !dir.isDirectory()) { toast("目录不可读"); return; }
        final java.io.File[] fs = dir.listFiles();
        final java.util.List<java.io.File> dirs = new java.util.ArrayList<java.io.File>();
        final java.util.List<java.io.File> imgs = new java.util.ArrayList<java.io.File>();
        if (fs != null) {
            for (int i = 0; i < fs.length; i++) {
                java.io.File f = fs[i];
                if (f == null || f.getName().startsWith(".")) continue;
                if (f.isDirectory()) dirs.add(f);
                else {
                    String nm = f.getName().toLowerCase();
                    if (nm.endsWith(".jpg") || nm.endsWith(".jpeg") || nm.endsWith(".png")
                            || nm.endsWith(".webp") || nm.endsWith(".bmp")) imgs.add(f);
                }
            }
        }
        final boolean hasUp = dir.getParentFile() != null;
        java.util.List<String> labels = new java.util.ArrayList<String>();
        final java.util.List<java.io.File> entries = new java.util.ArrayList<java.io.File>();
        if (hasUp) { labels.add(".. 上级目录"); entries.add(null); }
        labels.add("清除背景图（恢复默认）"); entries.add(null);
        for (int i = 0; i < dirs.size(); i++) { labels.add("▣ " + dirs.get(i).getName()); entries.add(dirs.get(i)); }
        for (int i = 0; i < imgs.size(); i++) { labels.add("[图] " + imgs.get(i).getName()); entries.add(imgs.get(i)); }
        final String[] arr = labels.toArray(new String[0]);
        String pth = dir.getAbsolutePath();
        String title = "选择背景图 · " + (pth.length() > 34 ? ("…" + pth.substring(pth.length() - 34)) : pth);
        new AlertDialog.Builder(this).setTitle(title).setItems(arr, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                int off = hasUp ? 1 : 0;
                if (hasUp && w == 0) { browseBg(idx, dir.getParentFile()); return; }
                if (w == off) {
                    if (idx < tiles.size()) { tiles.get(idx).bg = ""; saveTiles(); renderTiles(); toast("已清除背景图"); }
                    return;
                }
                java.io.File f = entries.get(w);
                if (f == null) return;
                if (f.isDirectory()) { browseBg(idx, f); return; }
                applyBgFile(idx, f);
            }
        }).setNegativeButton("取消", null).show();
    }

    void applyBgFile(final int idx, final java.io.File src) {
        try {
            java.io.File dst = new java.io.File(getFilesDir(),
                    "tile_bg_" + idx + "_" + System.currentTimeMillis() + ".img");
            java.io.FileInputStream in = new java.io.FileInputStream(src);
            java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close(); out.flush(); out.close();
            if (idx >= 0 && idx < tiles.size()) {
                tiles.get(idx).bg = dst.getAbsolutePath();
                saveTiles(); renderTiles();
                toast("已设置背景图");
            }
        } catch (Throwable t) { toast("设置背景图失败：" + t); }
    }

    void drawerAppMenu(final String label, final String pkg, final String act) {
        final String[] items = {"添加到桌面", "卸载此应用"};
        new AlertDialog.Builder(this).setTitle(label).setItems(items, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) addTileByApp(label, pkg, act);
                else if (w == 1) confirmUninstall(label, pkg);
            }
        }).setNegativeButton("取消", null).show();
    }

    void confirmUninstall(final String label, final String pkg) {
        new AlertDialog.Builder(this).setTitle("卸载 " + label)
                .setMessage("包名：" + pkg + "\n确定卸载这个应用？")
                .setPositiveButton("卸载", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { doUninstall(pkg); }
                })
                .setNegativeButton("取消", null).show();
    }

    void doUninstall(final String pkg) {
        try {
            if (Shell.hasRoot()) {
                final String r = Shell.exec("pm uninstall --user 0 " + pkg, 15000);
                toast(r != null && r.contains("Success") ? ("已卸载 " + pkg) : ("卸载失败：" + (r == null ? "" : r.trim())));
                closeDrawer();
            } else {
                Intent i = new Intent(Intent.ACTION_DELETE);
                i.setData(android.net.Uri.parse("package:" + pkg));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                closeDrawer();
            }
            invalidateDrawer();
        } catch (Throwable t) { toast("无法卸载：" + t); }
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
        enableEditOnClick(filter);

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
        AlertDialog adlg = new AlertDialog.Builder(this).setTitle("选择应用（第三方在前）").setView(root2)
                .setNegativeButton("取消", null).show();
        hideImeUntilClick(adlg);
    }


    /** 选中应用后：列出该应用内部可启动的页面供选择。 */
    void pickActivityFor(final int idx, final String appLabel, final String pkg) {
        final List<ActivityInfo> acts = loadAppActivities(pkg);
        if (acts.isEmpty()) { toast("该应用没有可启动页面"); return; }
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
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        try {
            Intent main = new Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            main.setPackage(pkg);
            List<ResolveInfo> ris = getPackageManager().queryIntentActivities(main, 0);
            for (int i = 0; i < ris.size(); i++) {
                ActivityInfo ai = ris.get(i).activityInfo;
                if (ai != null && seen.add(ai.name)) out.add(ai);
            }
        } catch (Throwable ignored) {}
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(pkg, PackageManager.GET_ACTIVITIES);
            if (pi.activities != null) {
                for (int i = 0; i < pi.activities.length; i++) {
                    ActivityInfo ai = pi.activities[i];
                    if (ai == null || !ai.exported) continue;
                    if (seen.add(ai.name)) out.add(ai);
                }
            }
        } catch (Throwable ignored) {}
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
            t.bg = f.length > 4 ? f[4] : "";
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
              .append(t.autorun ? "1" : "0")
              .append((char) 1)
              .append(t.bg == null ? "" : t.bg);
        }
        sp.edit().putString("tiles", sb.toString()).commit();
    }

    /** v64: 读本地已缓存的海报文件列表（按文件名排序）。 */
    /** v68: 首启把 assets/posters 里的 24 张最新海报拷到私有目录（离线可用，4.4 也能用）。 */
    void seedPostersFromAssets() {
        try {
            java.io.File dir = new java.io.File(getFilesDir(), "tile_poster");
            if (!dir.exists()) dir.mkdirs();
            java.io.File marker = new java.io.File(dir, ".seeded_v68");
            if (marker.exists()) return;
            String[] names = getAssets().list("posters");
            if (names == null || names.length == 0) return;
            int n = 0;
            for (String nm : names) {
                if (!nm.endsWith(".jpg")) continue;
                java.io.File dst = new java.io.File(dir, nm);
                if (dst.isFile() && dst.length() > 4096) { n++; continue; }
                java.io.InputStream in = getAssets().open("posters/" + nm);
                java.io.FileOutputStream o = new java.io.FileOutputStream(dst);
                byte[] buf = new byte[16384];
                int r;
                while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
                in.close(); o.flush(); o.close();
                n++;
            }
            java.io.FileOutputStream m = new java.io.FileOutputStream(marker);
            m.write("1".getBytes()); m.close();
            L.i("海报: 从 assets 种入 " + n + " 张");
        } catch (Throwable t) { L.i("海报 seed 失败: " + t); }
    }

    void loadPosterCache() {
        try {
            seedPostersFromAssets();
            java.io.File dir = new java.io.File(getFilesDir(), "tile_poster");
            posterFiles.clear();
            if (!dir.isDirectory()) return;
            java.io.File[] fs = dir.listFiles();
            if (fs == null) return;
            java.util.List<String> names = new ArrayList<String>();
            for (java.io.File f : fs) {
                if (f.isFile() && f.length() > 4096) names.add(f.getName());
            }
            Collections.sort(names);
            for (String n : names) posterFiles.add(new java.io.File(dir, n).getAbsolutePath());
        } catch (Throwable ignored) {}
    }

    /** v64: 该大图标该用的网络海报路径（没有则 null）。 */
    String posterFor(int idx) {
        if (posterFiles.isEmpty()) return null;
        String path = posterFiles.get(idx % posterFiles.size());
        if (new java.io.File(path).length() > 4096) return path;
        return null;
    }

    /** v64: 后台拉 B 站榜单（电影→电视剧→国创→番剧 交错），下载封面存本地。 */
    void ensurePosters() {
        if (posterLoading) return;
        if (posterFiles.size() >= 8) return;   // 已有缓存，不再拉
        posterLoading = true;
        posterThread = new Thread(new Runnable() { public void run() {
            try {
                java.util.List<java.util.List<String>> all = new ArrayList<java.util.List<String>>();
                for (String u : POSTER_URLS) {
                    java.util.List<String> one = new ArrayList<String>();
                    try {
                        String body = httpGet(u, "https://movie.douban.com/");
                        if (body == null) continue;
                        // 简易解析 "cover":"https://..."（不用 org.json，保持低版本兼容）
                        int from = 0, cnt = 0;
                        while (cnt < POSTER_PER_TYPE) {
                            int k = body.indexOf("\"cover\":\"", from);
                            if (k < 0) break;
                            int e = body.indexOf('"', k + 9);
                            if (e < 0) break;
                            String url = body.substring(k + 9, e).replace("\\/", "/");
                            // v65: 封面统一走 http —— Android 4.4 的 TLS 栈握不上 hdslb 的 HTTPS
                            if (url.startsWith("https://")) url = "http://" + url.substring(8);
                            if (url.startsWith("http") && !url.endsWith(".gif")) one.add(url);
                            from = e + 1;
                            cnt++;
                        }
                    } catch (Throwable ignored) {}
                    all.add(one);
                }
                // 交错：电影1、电视剧1、国创1、番剧1、电影2...
                java.util.List<String> merged = new ArrayList<String>();
                for (int i = 0; i < POSTER_PER_TYPE; i++) {
                    for (int j = 0; j < all.size(); j++) {
                        if (i < all.get(j).size()) merged.add(all.get(j).get(i));
                    }
                }
                java.io.File dir = new java.io.File(getFilesDir(), "tile_poster");
                if (!dir.exists()) dir.mkdirs();
                int saved = 0;
                // v65: 接口抓不到（如 4.4 上 https 不可用）就用静态兜底列表
                if (merged.size() < 6) {
                    for (String fb : POSTER_FALLBACK) merged.add(fb);
                }
                for (int i = 0; i < merged.size() && i < 24; i++) {
                    java.io.File dst = new java.io.File(dir, String.format("%02d.jpg", i));
                    if (dst.isFile() && dst.length() > 4096) { saved++; continue; }
                    byte[] b = httpGetBytes(merged.get(i), "https://movie.douban.com/", 4 * 1024 * 1024);
                    if (b == null || b.length < 4096) continue;
                    java.io.FileOutputStream o = new java.io.FileOutputStream(dst);
                    o.write(b); o.flush(); o.close();
                    saved++;
                }
                final boolean ok = saved > 0;
                L.i("海报下载: 候选 " + merged.size() + " 张，成功 " + saved);
                runOnUiThread(new Runnable() { public void run() {
                    loadPosterCache();
                    renderTiles();
                    if (ok) toast("已加载网络海报");
                    else toast("网络海报加载失败");
                } });
            } catch (Throwable ignored) {}
            posterLoading = false;
        } });
        posterThread.start();
    }

    String httpGet(String url, String referer) throws java.io.IOException {
        byte[] b = httpGetBytes(url, referer, 512 * 1024);
        return b == null ? null : new String(b, "UTF-8");
    }

    byte[] httpGetBytes(String url, String referer, int max) throws java.io.IOException {
        // v69: 手动跟随重定向（Java 的 setInstanceFollowRedirects 不跟随 http→https 的 301/307）
        String cur = url;
        for (int hop = 0; hop < 6; hop++) {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(cur).openConnection();
            c.setConnectTimeout(9000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
            if (referer != null) c.setRequestProperty("Referer", referer);
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                try { c.disconnect(); } catch (Throwable ignored) {}
                if (loc == null || loc.length() == 0) return null;
                if (loc.startsWith("/")) {
                    java.net.URL bu = new java.net.URL(cur);
                    loc = bu.getProtocol() + "://" + bu.getHost() + loc;
                }
                cur = loc;
                continue;
            }
            if (code / 100 != 2) { try { c.disconnect(); } catch (Throwable ignored) {} return null; }
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            java.io.InputStream in = c.getInputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > max) break;
            }
            in.close();
            try { c.disconnect(); } catch (Throwable ignored) {}
            return bo.toByteArray();
        }
        return null;
    }

    /** 应用桌面背景：壁纸用底层 ImageView 全屏 CENTER_CROP 铺满。无图则用底色。 */
    void applyWallpaper() {
        try {
            if (wallView == null) return;
            java.io.File f = new java.io.File(getFilesDir(), "htwallpaper.jpg");
            if (!f.isFile()) {
                runOnUiThread(new Runnable() { public void run() {
                    try { wallView.setImageResource(R.drawable.ht_default_wallpaper); } catch (Throwable ignored) {}
                } });
                return;
            }
            final android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bmp == null) {
                runOnUiThread(new Runnable() { public void run() {
                    try { wallView.setImageResource(R.drawable.ht_default_wallpaper); } catch (Throwable ignored) {}
                } });
                return;
            }
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        wallView.setImageBitmap(bmp);
                        wallView.invalidate();
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            try { wallView.setImageResource(R.drawable.ht_default_wallpaper); } catch (Throwable ignored) {}
        }
    }
}
