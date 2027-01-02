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
import java.util.Calendar;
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
    FrameLayout scroll;   // v112: 主页固定不滚动（原 ScrollView 会在上下滑动时整体位移）
    LinearLayout grid;
    LinearLayout drawer;
    ScrollView drawerScroll;
    int cols = 4;
    static final int TILE_PAD_DP = 20;
    static final float TILE_ASPECT = 3f / 4f; // v80: 宽:高 = 3:4（海报比例），高度由宽度换算
    // v77: TILE_PAD_DP = 外圈光晕边距（≥最大模糊半径，否则光会被视图裁成方形）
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
    int clockSec = -1; // v122: 时钟刷新时记住的秒（0..59），用于对齐下一整分钟
    android.widget.ImageView wallView;
    View headerView;
    Button ctrlBtn, dServerBtn, dCloseBtn;
    public static LauncherActivity inst;
    // v86b: 桌面模式下当前获得焦点的输入框（AlertDialog 里的 EditText），
    // 供 MainActivity.appendOwnInput / setOwnInput 直写，解决 ht遥控 ~输入~ 写不进去
    public static EditText activeEdit;
    final List<View> tileBtns = new ArrayList<View>();
    final List<View> drawerCells = new ArrayList<View>();
    // v56: 抽屉分批加载
    List<ResolveInfo> drawerApps = null;      // 全部应用（缓存）
    LinearLayout drawerBox;                     // 抽屉内容容器
    int drawerLoaded = 0;                      // 已加载数量
    static final int DRAWER_PAGE = 20;         // 首批/每批数量
    Runnable drawerMoreRunnable;
    // v81: 目录覆盖抽屉 —— 点开目录时临时把抽屉内容换成目录内的应用
    int openFolderIdx = -1;
    List<View> savedFolderCells = null;
    List<ResolveInfo> savedFolderApps = null;
    LinearLayout savedFolderBox = null;
    int savedFolderLoaded = 0;
    TextView dTitle;
    float downX;
    boolean downEdgeLeft, downEdgeRight;
    // v64: 网络影视海报（B 站榜单：电影 / 国内电视剧 / 国创动漫）依次做无自定义背景的大图标底图
    /** v74: 豆瓣「按最近更新」三个分类：0=电影、1=电视剧、2=动漫。
     *  大图标按 电影1 / 电视剧1 / 动漫1 / 电影2 / 电视剧2 / 动漫2 … 依次循环取图。 */
    // v132: 海报来源修正 —— 旧版出现的「桌面海报和豆瓣/B站现在的内容完全不同」根因：
    //   1) 4.4 走的 B 站 ranking/v2?rid=23|11|1 榜单接口数据早已停更（实测 rid=23/11 冻结在 2020-10，
    //      rid=1 冻结在 2025-04），下载到的全是几年前的老图；改用仍实时更新的 newlist（返回当天投稿）；
    //   2) 高版本豆瓣第三类 movie&tag=动画 返回千与千寻等老片，换成 movie&tag=最新（当前新片），
    //      三类均为实时更新：电影·热门 / 电视剧·国产剧 / 电影·最新；
    //   3) 缓存原来永不过期，加 3 天有效期 + 版本号升到 132，旧图自动作废重拉。
    static final String[] POSTER_URLS = {
            "https://movie.douban.com/j/search_subjects?type=movie&tag=%E7%83%AD%E9%97%A8&page_limit=20&page_start=0", // 电影·热门
            "https://movie.douban.com/j/search_subjects?type=tv&tag=%E5%9B%BD%E4%BA%A7%E5%89%A7&page_limit=20&page_start=0", // 电视剧·国产剧
            "https://movie.douban.com/j/search_subjects?type=movie&tag=%E6%9C%80%E6%96%B0&page_limit=20&page_start=0" // 电影·最新
    };
    static final String[] POSTER_KEYS = { "\"cover\":\"", "\"cover\":\"", "\"cover\":\"" };
    /** v132: Android 4.4(API19) TLS 栈握不上豆瓣，改走 B 站 HTTP 明文「最新投稿」接口（实时更新）。
     *  分区与豆瓣三类对应：23=电影、11=电视剧、1=动画。 */
    static final String[] POSTER_URLS_KITKAT = {
            "http://api.bilibili.com/x/web-interface/newlist?rid=23&ps=20&pn=1",
            "http://api.bilibili.com/x/web-interface/newlist?rid=11&ps=20&pn=1",
            "http://api.bilibili.com/x/web-interface/newlist?rid=1&ps=20&pn=1"
    };
    static final String[] POSTER_KEYS_KITKAT = { "\"pic\":\"", "\"pic\":\"", "\"pic\":\"" };
    /** v132: 4.4 主源全空时的兜底 —— 只取实时数据：全站总榜(rid=0) + 热门分页。 */
    static final String[] POSTER_URLS_KITKAT_FALLBACK = {
            "http://api.bilibili.com/x/web-interface/ranking/v2?rid=0&type=all",
            "http://api.bilibili.com/x/web-interface/popular?ps=20&pn=1",
            "http://api.bilibili.com/x/web-interface/popular?ps=20&pn=2"
    };
    /** v132: 高版本豆瓣全空时的兜底（B 站 HTTPS 当前投稿，字段 pic）。 */
    static final String[] POSTER_URLS_HTTPS_FALLBACK = {
            "https://api.bilibili.com/x/web-interface/newlist?rid=23&ps=20&pn=1",
            "https://api.bilibili.com/x/web-interface/newlist?rid=11&ps=20&pn=1",
            "https://api.bilibili.com/x/web-interface/newlist?rid=1&ps=20&pn=1"
    };
    /** v132: 海报缓存有效期 3 天，过期自动重拉，长期跟随豆瓣/B站当前内容。 */
    static final long POSTER_TTL_MS = 3L * 24 * 3600 * 1000L;
    static final int POSTER_VER = 132;
    final List<String> posterFiles = new ArrayList<String>();
    volatile boolean posterLoading = false;
    Thread posterThread;
    boolean cacheInvalidated = false;   // v80: 首次启动（缓存被清空）标记
    boolean netWaitRunning = false;     // 等待网络线程是否在跑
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
        tileH = Math.round(dp(64) / TILE_ASPECT) + dp(TILE_PAD_DP) * 2; // v80: 由 renderTiles 按宽度换算
        tileGap = dp(19); // v99/v120: 图标间距 19dp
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
        // v122: 时钟调度统一由 onResume 启动（进桌面即刷新并记住秒）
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
        // v122: 进入桌面立即刷新一次并记住当前秒，之后按对齐的整分钟（秒数进位）刷新
        ui.removeCallbacks(clockRunnable);
        ui.post(clockRunnable);
        // v80: 不再每次进桌面都重拉海报；只在还没有缓存时补拉一次
        try {
            loadPosterCache();
            ensurePosters(cacheInvalidated);
            cacheInvalidated = false;
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onPause() {
        // v122: 离开桌面窗口后停止时钟调度，回到桌面时重新记住秒并对齐下一整分钟
        ui.removeCallbacks(clockRunnable);
        super.onPause();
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
        if (openFolderIdx >= 0) { exitFolderView(); return; }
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

    /** v122: 刷新时记住当前的秒，等到秒数涨到 60（分钟进位）时再刷新；此后桌面窗口内按 1 分钟刷新。 */
    final Runnable clockRunnable = new Runnable() {
        public void run() {
            Calendar cal = Calendar.getInstance();
            clockSec = cal.get(Calendar.SECOND);
            updateClock(cal.getTime());
            // 距下一整分钟的毫秒数；+50ms 避免提前几毫秒触发导致仍显示旧分钟
            long delay = (60L - clockSec) * 1000L - cal.get(Calendar.MILLISECOND) + 50L;
            if (delay < 50L) delay = 50L;
            if (delay > 60050L) delay = 60050L;
            ui.postDelayed(this, delay);
        }
    };

    void updateClock() {
        updateClock(new Date());
    }

    void updateClock(Date now) {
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

        // v112: 主页容器改为 FrameLayout —— 上下滑动不再带动整个主页界面移动；
        // 上滑拉抽屉仍由 dispatchTouchEvent 手势处理，抽屉内滚动仍走 drawerScroll
        scroll = new FrameLayout(this);
        scroll.setBackgroundColor(0x00000000);
        scroll.setVerticalScrollBarEnabled(false);
        // v77: 允许子视图光晕画到外面（否则会被容器边缘裁掉）
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        // v117/v120: 底部留白从 56dp 收到 10dp，左右从 28dp 收到 14dp，让大图标更大且贴容器底部
        content.setPadding(dp(14), dp(24), dp(14), dp(10));
        content.setClipChildren(false);
        content.setClipToPadding(false);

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
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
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
        cbgF.setColor(0xFF2DD4BF);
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
        dTitle = new TextView(this);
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
        // v113: 首次 renderTiles 时 View 尚未 layout，header/容器高度都是 0；
        // layout 完成后按真实高度重算一次，约束图标行不越过日期
        root.post(new Runnable() { @Override public void run() { renderTiles(); } });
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
            downX = e.getX();
            int ww = (root != null) ? root.getWidth() : 0;
            downEdgeLeft = e.getX() <= dp(48);
            downEdgeRight = ww > 0 && e.getX() >= ww - dp(48);
            dragging = false;
        } else if (a == MotionEvent.ACTION_MOVE) {
            float dy = e.getY() - downY;
            float dxm = e.getX() - downX;
            if (dy < -dp(70) || dy > dp(70) || dxm < -dp(70) || dxm > dp(70)) dragging = true;
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            // v81: 目录视图中从屏幕左/右边缘向内滑 => 返回原抽屉
            try {
                if (openFolderIdx >= 0 && drawerOpen && dragging) {
                    float dxu = e.getX() - downX;
                    float dyu = e.getY() - downY;
                    if (Math.abs(dxu) > dp(60) && Math.abs(dxu) > Math.abs(dyu) * 1.2f
                            && ((downEdgeLeft && dxu > 0) || (downEdgeRight && dxu < 0))) {
                        exitFolderView();
                        dragging = false;
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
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
        // v121: 弹窗显示时把遥控按键（含返回）转发给弹窗，不操作背后的桌面图标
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
            // v94: 主界面（非抽屉）不重算纵向滚动 —— 之前每次左右切换焦点都会 scrollToShow，
            // 把整屏往上顶一下（时钟被滚出视野、标签跳动）。抽屉里仍按需滚动。
            if (drawerOpen && drawerScroll != null) scrollToShow(drawerScroll, target, 24);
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
        // v114: grid 由 weight=1 填满 header 下方空间，行 Gravity.BOTTOM 贴容器底部；
        // 清掉旧的 minHeight（按全屏高度计算，会把 grid 顶高导致图标位置偏移）
        grid.setMinimumHeight(0);
        int availH = 0;
        try {
            int sh0 = (scroll != null && scroll.getHeight() > 0)
                    ? scroll.getHeight() : getResources().getDisplayMetrics().heightPixels;
            int hh = (headerView != null && headerView.getHeight() > 0) ? headerView.getHeight() : dp(190);
            // v113/v117/v120: 主页固定不滚动 —— 图标行顶部必须落在日期下方（额外留 8dp 安全间距）
            // 与 content.setPadding(14,24,14,10) 同步：grid 可用高 = sh0 - 24dp - 10dp - header
            availH = Math.max(dp(140), sh0 - hh - dp(10) - dp(24) - dp(8));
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
        avail -= dp(14) * 2;
        final int maxCols = 5;
        int showCols = Math.min(n, maxCols);
        if (showCols < 1) showCols = 1;
        cols = showCols;
        int gap = tileGap;
        // v57/v120: 宽度固定按 5 列铺满（不满 5 个时每格仍为 5 列宽度）；
        // 去掉原先 cellW<64dp 强行抬到 64dp 的钳制（窄屏下会撑出屏幕），改为不超过可用宽度的下限
        int maxFit = (avail - gap * (maxCols - 1)) / maxCols;
        if (maxFit < dp(40)) maxFit = dp(40);
        int cellW = maxFit;
        // v80: 固定宽高比 3:4 —— 宽度算完后高度按比例确定，并补偿两侧光晕边距
        tileH = Math.round(cellW / TILE_ASPECT) + dp(TILE_PAD_DP) * 2;
        // v113: 图标行高于日期下方可用空间时等比缩小，避免 Gravity.BOTTOM 把整行顶出上边遮住日期
        if (availH > 0 && tileH > availH) {
            tileH = availH;
            cellW = Math.min(maxFit, Math.max(dp(40),
                    Math.round((tileH - dp(TILE_PAD_DP) * 2) * TILE_ASPECT)));
        }

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL | Gravity.CENTER_HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        int padPx = dp(TILE_PAD_DP);
        for (int c = 0; c < n; c++) {
            // v75: 控件外框 = 内容宽 + 两侧光晕边距；边距用负 margin 吃掉，视觉位置不变
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(cellW + padPx * 2, tileH);
            cp.leftMargin = (c == 0 ? 0 : gap / 2) - padPx;
            cp.rightMargin = (c == n - 1 ? 0 : gap / 2) - padPx;
            row.addView(all.get(c), cp);
        }
        if (n <= maxCols) {
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, tileH);
            grid.addView(row, rlp);
        } else {
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.setClipChildren(false);
            hs.setClipToPadding(false);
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
        RoundedBox box = new RoundedBox(this, 22f);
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

        // v110: 名称区底部遮罩 —— 高度dp34（文字上下各3dp），整体降低不透明度，遮罩隐约可见
        View scrim = new View(this);
        // 横向渐变：整体降透明度，中间隐约可见，向左右平滑渐隐
        final android.graphics.drawable.GradientDrawable gdH = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x00000000, 0x14000000, 0x2A000000, 0x40000000, 0x5A000000,
                        0x66000000, 0x66000000, 0x5A000000, 0x40000000, 0x2A000000, 0x14000000, 0x00000000});
        // v111: 纵向渐变 —— 上下边界完全透明带不再统一 1.5dp，
        // 沿横向从中间 0.5dp 平滑过渡到左右两边 1.5dp，过渡带随之收窄/加宽
        final float edgeMidDp = 0.5f;         // 横向中间处边界完全透明宽度
        final float edgeSideDp = 1.5f;        // 横向两侧边界完全透明宽度
        final int coreAlpha = 0x66;           // 中间不透明度
        android.graphics.drawable.Drawable gdV = new android.graphics.drawable.Drawable() {
            android.graphics.Bitmap cache;
            int cw, ch;
            @Override public void draw(android.graphics.Canvas c) {
                android.graphics.Rect b = getBounds();
                int w = b.width(), h = b.height();
                if (w <= 0 || h <= 0) return;
                if (cache == null || cw != w || ch != h) {
                    cw = w; ch = h;
                    cache = android.graphics.Bitmap.createBitmap(w, h,
                            android.graphics.Bitmap.Config.ARGB_8888);
                    float d = getResources().getDisplayMetrics().density;
                    float eMid = edgeMidDp * d;
                    float eSide = edgeSideDp * d;
                    float top1 = h / 3f;
                    float bot1 = h * 2f / 3f;
                    int[] px = new int[w * h];
                    for (int x = 0; x < w; x++) {
                        float side = Math.abs((x + 0.5f) / w * 2f - 1f); // 0=正中, 1=左右两端
                        float edge = eMid + (eSide - eMid) * side;
                        float top0 = edge;
                        float bot0 = h - edge;
                        for (int y = 0; y < h; y++) {
                            int a;
                            if (y <= top0 || y >= bot0) a = 0;
                            else if (y < top1) a = (int) (coreAlpha * (y - top0) / (top1 - top0));
                            else if (y <= bot1) a = coreAlpha;
                            else a = (int) (coreAlpha * (bot0 - y) / (bot0 - bot1));
                            px[y * w + x] = (a << 24); // 纯黑 + alpha
                        }
                    }
                    cache.setPixels(px, 0, w, 0, 0, w, h);
                }
                c.drawBitmap(cache, b.left, b.top, null);
            }
            @Override public void setAlpha(int a) {}
            @Override public void setColorFilter(android.graphics.ColorFilter f) {}
            @Override public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
        scrim.setBackgroundDrawable(new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{gdH, gdV}));
        FrameLayout.LayoutParams slp2 = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(34));
        slp2.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        // 文字中心在底部上 dp(38)，遮罩高 dp(34) 中心在底部上 dp(17)，底部取 dp(21) 使中心落在文字中间
        slp2.bottomMargin = dp(21);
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
    /** v77: 圆角卡片（22dp）—— 内容裁圆角；光晕全部落在 pad 内，不会被视图边界裁成方块；向外+向内双向雾化。 */
    static class RoundedBox extends FrameLayout {
        final float radius;
        final float d;
        final Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF rf = new RectF();
        final Path path = new Path();
        final float pad;

        RoundedBox(android.content.Context c, float radiusDp) {
            super(c);
            d = getResources().getDisplayMetrics().density;
            radius = radiusDp * d;
            pad = TILE_PAD_DP * d;
            setPadding(Math.round(pad), Math.round(pad), Math.round(pad), Math.round(pad));
            setClipChildren(false);
            setWillNotDraw(false);
            try { setLayerType(View.LAYER_TYPE_SOFTWARE, null); } catch (Throwable ignored) {}
        }

        @Override
        public void setPressed(boolean pressed) {
            super.setPressed(pressed);
            invalidate();
        }

        @Override
        public void setBackgroundDrawable(android.graphics.drawable.Drawable bg) {
            super.setBackgroundDrawable(bg);
            try { setDefaultFocusHighlightEnabled(false); } catch (Throwable ignored) {}
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) { super.dispatchDraw(canvas); return; }
            float l = pad, t = pad, r = w - pad, bb = h - pad;
            if (r <= l || bb <= t) { super.dispatchDraw(canvas); return; }

            rf.set(l, t, r, bb);
            path.reset();
            path.addRoundRect(rf, radius, radius, Path.Direction.CW);

            boolean on = isFocused() || isPressed();

            if (on) {
                // v94: 单层圆角描边 + 模糊阴影（贴图标圆角），不再叠 4 层不同半径的实心矩形，
                // 避免看起来像个大方形框
                gp.setStyle(Paint.Style.STROKE);
                gp.setStrokeWidth(d * 2f);
                gp.setColor(0x995EEAD4);
                gp.setShadowLayer(d * 12f, 0f, 0f, 0xFF14B8A6);
                canvas.drawRoundRect(rf, radius, radius, gp);
                gp.clearShadowLayer();
            }

            // 内容（裁圆角）
            canvas.save();
            canvas.clipPath(path);
            super.dispatchDraw(canvas);
            canvas.restore();

            if (on) {
                // v94: 向内一层柔光（贴圆角内缘），层次少一点更柔和
                gp.setStyle(Paint.Style.STROKE);
                gp.setStrokeWidth(d * 3f);
                gp.setColor(0x70A5F3FC);
                gp.setShadowLayer(d * 5f, 0f, 0f, 0xCC2DD4BF);
                canvas.drawRoundRect(rf, radius, radius, gp);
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
        b.setBackgroundDrawable(roundBg(0xFF1F2937, 0xFF2DD4BF, dp(10)));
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
        int glow = accent ? 0xFF14B8A6 : 0xFF2DD4BF;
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
        new DialogRemote.Builder(this).setTitle("ht 桌面").setItems(items, new DialogInterface.OnClickListener() {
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
            drawerApps = null;
            openFolderIdx = -1;
        }
        if (drawerApps == null) {
            List<ResolveInfo> all0 = loadApps();
            java.util.Set<String> inFolder = new java.util.HashSet<String>();
            List<String[]> fs0 = loadFolders();
            for (int i = 0; i < fs0.size(); i++) {
                String[] pk = fs0.get(i)[1].split(",");
                for (int j = 0; j < pk.length; j++) inFolder.add(pk[j]);
            }
            if (!inFolder.isEmpty()) {
                List<ResolveInfo> left = new ArrayList<ResolveInfo>();
                for (int i = 0; i < all0.size(); i++) {
                    if (!inFolder.contains(all0.get(i).activityInfo.packageName)) left.add(all0.get(i));
                }
                all0 = left;
            }
            drawerApps = all0;
            drawerLoaded = 0;
        }
        if (drawerLoaded == 0) {
            if (dTitle != null) dTitle.setText("全部应用");
            buildDrawerFolders();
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

    /** v80b: 抽屉顶部目录条 —— 每个目录一个格子，点开查看该目录里的应用。 */
    void buildDrawerFolders() {
        if (drawerBox == null) return;
        // v80b: 先移除旧目录条，避免重复叠加
        for (int i = drawerBox.getChildCount() - 1; i >= 0; i--) {
            View ch = drawerBox.getChildAt(i);
            if (ch != null && "__folder_bar__".equals(ch.getTag())) drawerBox.removeViewAt(i);
        }
        List<String[]> fs = loadFolders();
        if (fs.isEmpty()) return;
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setTag("__folder_bar__");
        TextView t = new TextView(this);
        t.setText("目录");
        t.setTextColor(0xFFB6C2D4);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        bar.addView(t);
        int cols2 = 5, gap2 = dp(12), cellH2 = dp(110);
        for (int i = 0; i < fs.size(); i += cols2) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, cellH2));
            for (int c = 0; c < cols2; c++) {
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, cellH2, 1f);
                if (i + c < fs.size()) {
                    final int fi = i + c;
                    View b = folderCell(fi, fs.get(fi));
                    b.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { showFolder(fi); }
                    });
                    b.setOnLongClickListener(new View.OnLongClickListener() {
                        public boolean onLongClick(View v) {
                            folderMenu(fi); return true;
                        }
                    });
                    drawerCells.add(b);
                    r.addView(b, cp);
                } else {
                    r.addView(new View(this), cp);
                }
            }
            bar.addView(r);
        }
        drawerBox.addView(bar, 0);
    }

    /** v81: 目录视图 —— 复用抽屉布局覆盖抽屉；返回键/边缘内滑可回原抽屉。 */
    void showFolder(final int fi) {
        final List<String[]> fs = loadFolders();
        if (fi < 0 || fi >= fs.size()) return;
        final String name = fs.get(fi)[0];
        String[] pkgs = fs.get(fi)[1].split(",");
        final List<String> usePkgs = new ArrayList<String>();
        for (int i = 0; i < pkgs.length; i++) if (pkgs[i] != null && pkgs[i].trim().length() > 0) usePkgs.add(pkgs[i].trim());
        if (usePkgs.isEmpty()) { toast("目录是空的"); return; }
        if (drawerBox == null) return;
        if (openFolderIdx < 0) {
            savedFolderCells = new ArrayList<View>(drawerCells);
            savedFolderApps = drawerApps;
            savedFolderBox = drawerBox;
            savedFolderLoaded = drawerLoaded;
        }
        // 目录内应用的 ResolveInfo 列表（和全量抽屉同一套应用格渲染）
        List<ResolveInfo> target = new ArrayList<ResolveInfo>();
        for (int i = 0; i < usePkgs.size(); i++) {
            String p0 = usePkgs.get(i);
            ResolveInfo found = null;
            try {
                Intent li = new Intent(Intent.ACTION_MAIN);
                li.addCategory(Intent.CATEGORY_LAUNCHER);
                li.setPackage(p0);
                List<ResolveInfo> ris = getPackageManager().queryIntentActivities(li, 0);
                if (ris.size() > 0) found = ris.get(0);
            } catch (Throwable ignored) {}
            if (found == null) {
                try {
                    ResolveInfo ri = new ResolveInfo();
                    ri.activityInfo = new ActivityInfo();
                    ri.activityInfo.packageName = p0;
                    ri.activityInfo.name = "";
                    found = ri;
                } catch (Throwable ignored) {}
            }
            if (found != null) target.add(found);
        }
        if (target.isEmpty()) { toast("目录是空的"); return; }
        openFolderIdx = fi;
        drawerApps = target;
        drawerBox = new LinearLayout(this);
        drawerBox.setOrientation(LinearLayout.VERTICAL);
        drawerBox.setPadding(0, dp(12), 0, dp(24));
        drawerLoaded = 0;
        drawerCells.clear();
        drawerScroll.removeAllViews();
        drawerScroll.addView(drawerBox);
        while (drawerLoaded < drawerApps.size()) appendDrawerPage(DRAWER_PAGE);
        if (dTitle != null) dTitle.setText(name);
        try { drawerScroll.scrollTo(0, 0); } catch (Throwable ignored) {}
        drawer.post(new Runnable() { public void run() {
            try { if (drawerCells.size() > 0) drawerCells.get(0).requestFocus(); } catch (Throwable ignored) {}
        } });
    }

    /** v81: 退出目录视图，回到原来的全部应用抽屉。 */
    void exitFolderView() {
        if (openFolderIdx < 0) return;
        openFolderIdx = -1;
        if (savedFolderApps != null) drawerApps = savedFolderApps;
        if (savedFolderBox != null) drawerBox = savedFolderBox;
        drawerLoaded = savedFolderLoaded;
        drawerScroll.removeAllViews();
        if (drawerBox != null) drawerScroll.addView(drawerBox);
        drawerCells.clear();
        if (savedFolderCells != null) drawerCells.addAll(savedFolderCells);
        savedFolderCells = null; savedFolderApps = null; savedFolderBox = null; savedFolderLoaded = 0;
        if (dTitle != null) dTitle.setText("全部应用");
        try { drawerScroll.scrollTo(0, 0); } catch (Throwable ignored) {}
    }

    /** v81: 把应用移出当前打开的目录。 */
    void removeAppFromFolder(final String pkg) {
        if (openFolderIdx < 0) return;
        final int fi0 = openFolderIdx;
        List<String[]> cur = loadFolders();
        if (fi0 >= cur.size()) return;
        StringBuilder sb = new StringBuilder();
        String[] ps = cur.get(fi0)[1].split(",");
        for (int k = 0; k < ps.length; k++) {
            if (ps[k] != null && ps[k].trim().equals(pkg)) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(ps[k] == null ? "" : ps[k].trim());
        }
        cur.get(fi0)[1] = sb.toString();
        saveFolders(cur);
        toast("已移出目录");
        refreshDrawerIfOpen();
        List<String[]> after = loadFolders();
        if (fi0 < after.size() && after.get(fi0)[1].trim().length() > 0) showFolder(fi0);
    }

    /** v81: 目录格 —— 外观同抽屉应用格：2 行 2 列最多 4 个应用小图标 + 目录名。 */
    View folderCell(final int fi, String[] fs) {
        final String name = fs[0];
        String[] pkgs = fs[1].split(",");
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(6), dp(6), dp(6), dp(6));
        cell.setFocusable(true);
        cell.setFocusableInTouchMode(true);
        cell.setClickable(true);
        // v82: 目录格——禁止内部 ImageView/TextView 抢焦点，确保遥控器方向键能选中目录格本身
        cell.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        cell.setBackgroundDrawable(roundBg(0x00000000, 0xFF2DD4BF, dp(12)));
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER);
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setGravity(Gravity.CENTER);
        int cnt = 0;
        for (int i = 0; i < pkgs.length && cnt < 4; i++) {
            String pp = pkgs[i] == null ? "" : pkgs[i].trim();
            if (pp.length() == 0) continue;
            try {
                Drawable d = getPackageManager().getApplicationIcon(pp);
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageDrawable(d);
                iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(34), dp(34));
                ilp.leftMargin = dp(2);
                ilp.rightMargin = dp(2);
                if (cnt < 2) r1.addView(iv, ilp); else r2.addView(iv, ilp);
                cnt++;
            } catch (Throwable ignored) {}
        }
        if (r1.getChildCount() > 0) cell.addView(r1);
        if (r2.getChildCount() > 0) cell.addView(r2);
        TextView tv = new TextView(this);
        tv.setText(name);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cell.addView(tv);
        fastTouch(cell);
        return cell;
    }

    /** v80b: 长按目录：重命名 / 移出应用 / 删除目录。 */
    void folderMenu(final int fi) {
        final List<String[]> fs0 = loadFolders();
        if (fi < 0 || fi >= fs0.size()) return;
        final String name = fs0.get(fi)[0];
        final String[] items = {"重命名目录", "移出应用…", "删除目录"};
        new DialogRemote.Builder(this).setTitle("目录「" + name + "」").setItems(items, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) {
                    final EditText et = new EditText(LauncherActivity.this);
                    et.setSingleLine(true); et.setText(name);
                    enableEditOnClick(et);
                    AlertDialog dlg = new DialogRemote.Builder(LauncherActivity.this).setTitle("重命名目录")
                            .setView(et)
                            .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface dd, int ww) {
                                    String nn = et.getText().toString().trim().replace('|', '_');
                                    if (nn.length() == 0) return;
                                    List<String[]> cur = loadFolders();
                                    if (fi < cur.size()) cur.get(fi)[0] = nn;
                                    saveFolders(cur); refreshDrawerIfOpen();
                                }
                            }).setNegativeButton("取消", null).show();
                    hideImeUntilClick(dlg);
                } else if (w == 1) {
                    List<String[]> cur = loadFolders();
                    if (fi >= cur.size()) return;
                    final String[] pkgs = cur.get(fi)[1].split(",");
                    if (pkgs.length == 0) { toast("目录是空的"); return; }
                    String[] names = new String[pkgs.length];
                    for (int i = 0; i < pkgs.length; i++) {
                        try { names[i] = String.valueOf(getPackageManager().getApplicationLabel(
                                getPackageManager().getApplicationInfo(pkgs[i], 0))); }
                        catch (Throwable e) { names[i] = pkgs[i]; }
                    }
                    new DialogRemote.Builder(LauncherActivity.this).setTitle("移出应用")
                            .setItems(names, new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface ddd, int wy) {
                                    List<String[]> cc = loadFolders();
                                    if (fi < cc.size()) {
                                        StringBuilder sb = new StringBuilder();
                                        String[] ps = cc.get(fi)[1].split(",");
                                        for (int k = 0; k < ps.length; k++) {
                                            if (k == wy) continue;
                                            if (sb.length() > 0) sb.append(',');
                                            sb.append(ps[k]);
                                        }
                                        cc.get(fi)[1] = sb.toString();
                                    }
                                    saveFolders(cc); refreshDrawerIfOpen();
                                }
                            }).setNegativeButton("取消", null).show();
                } else if (w == 2) {
                    List<String[]> cur = loadFolders();
                    if (fi < cur.size()) cur.remove(fi);
                    saveFolders(cur); refreshDrawerIfOpen();
                    toast("已删除目录");
                }
            }
        }).setNegativeButton("取消", null).show();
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
        // v84: 目录视图状态一并与缓存一起复位（否则残留的 savedFolder* 会把抽屉刷成空白）
        openFolderIdx = -1;
        savedFolderCells = null;
        savedFolderApps = null;
        savedFolderBox = null;
        savedFolderLoaded = 0;
        if (dTitle != null) dTitle.setText("全部应用");
        drawerApps = null;
        drawerLoaded = 0;
        drawerBox = null;
        drawerCells.clear();
        if (drawerScroll != null) drawerScroll.removeAllViews();
    }

    /** v84: 抽屉正开着时，改完目录立即重建刷新；没开着就等下次打开自然重建。 */
    void refreshDrawerIfOpen() {
        boolean open = drawer != null && drawer.getVisibility() == View.VISIBLE;
        invalidateDrawer();
        if (open) openDrawer();
    }

    void closeDrawer() {
        if (openFolderIdx >= 0) exitFolderView();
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
        b.setBackgroundDrawable(roundBg(0x00000000, 0xFF2DD4BF, dp(12)));
        fastTouch(b);
        try {
            if (pkg != null) {
                Drawable d = getPackageManager().getApplicationIcon(pkg);
                int sz = dp(44);
                d.setBounds(0, 0, sz, sz);
                b.setCompoundDrawables(null, d, null, null);
                b.setCompoundDrawablePadding(dp(6));
            }
        } catch (Throwable ignored) {}
        return b;
    }

    static final int MAX_TILES = 5;   // v80: 桌面最多 5 个大图标

    boolean canAddTile() {
        if (tiles.size() >= MAX_TILES) {
            toast("桌面最多 " + MAX_TILES + " 个大图标");
            return false;
        }
        return true;
    }

    /** v80b: 添加到桌面 —— 与桌面「修改应用」一致，先弹出该应用所有可外部打开的页面供选择。 */
    void addTileByApp(String label, String pkg, String act) {
        if (!canAddTile()) return;
        pickActivityFor(-1, label, pkg);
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
        new DialogRemote.Builder(this).setTitle("按钮菜单").setItems(items, new DialogInterface.OnClickListener() {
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
        AlertDialog dlg = new DialogRemote.Builder(this).setTitle("网络背景图网址").setView(et)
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
        AlertDialog rdlg = new DialogRemote.Builder(this).setTitle("修改按钮名称").setView(et)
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
                    activeEdit = et;
                    try {
                        android.view.inputmethod.InputMethodManager imm =
                                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                        if (imm != null) imm.hideSoftInputFromWindow(et.getWindowToken(), 0);
                    } catch (Throwable ignored) {}
                } else if (activeEdit == et) {
                    activeEdit = null;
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
        new DialogRemote.Builder(this).setTitle(title).setItems(arr, new DialogInterface.OnClickListener() {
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

    /** v80: 抽屉应用菜单 —— 增加「新建目录」「移动到目录」用于手动分类管理。 */
    void drawerAppMenu(final String label, final String pkg, final String act) {
        final boolean inFolder = openFolderIdx >= 0;
        final String[] items = inFolder
                ? new String[]{"添加到桌面", "新建目录并移入", "移动到目录", "移出目录", "卸载此应用"}
                : new String[]{"添加到桌面", "新建目录并移入", "移动到目录", "卸载此应用"};
        new DialogRemote.Builder(this).setTitle(label).setItems(items, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) addTileByApp(label, pkg, act);
                else if (w == 1) newFolderWithApp(label, pkg, act);
                else if (w == 2) moveAppToFolder(label, pkg, act);
                else if (w == 3) {
                    if (inFolder) removeAppFromFolder(pkg);
                    else confirmUninstall(label, pkg);
                } else if (w == 4) confirmUninstall(label, pkg);
            }
        }).setNegativeButton("取消", null).show();
    }

    // ---------------- v80: 应用目录（分类）管理 ----------------
    /** 目录表：每行 "目录名|pkg1,pkg2,..."，存 sp 的 "folders" 键。 */
    List<String[]> loadFolders() {
        List<String[]> out = new ArrayList<String[]>();
        String raw = sp.getString("folders", "");
        if (raw == null || raw.length() == 0) return out;
        String[] recs = raw.split("\n");
        for (int i = 0; i < recs.length; i++) {
            if (recs[i].length() == 0) continue;
            int bar = recs[i].indexOf('|');
            if (bar < 0) continue;
            out.add(new String[]{recs[i].substring(0, bar), recs[i].substring(bar + 1)});
        }
        return out;
    }

    void saveFolders(List<String[]> folders) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < folders.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(folders.get(i)[0]).append('|').append(folders.get(i)[1]);
        }
        sp.edit().putString("folders", sb.toString()).commit();
    }

    /** 新建目录并把该应用放进去。 */
    void newFolderWithApp(final String label, final String pkg, final String act) {
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("目录名称");
        enableEditOnClick(et);
        AlertDialog dlg = new DialogRemote.Builder(this).setTitle("新建目录并移入「" + label + "」").setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String name = et.getText().toString().trim();
                        if (name.length() == 0) { toast("目录名不能为空"); return; }
                        if (name.indexOf('|') >= 0) name = name.replace('|', '_');
                        List<String[]> fs = loadFolders();
                        boolean found = false;
                        for (int i = 0; i < fs.size(); i++) {
                            if (fs.get(i)[0].equals(name)) {
                                found = true;
                                if (!fs.get(i)[1].contains(pkg)) {
                                    fs.get(i)[1] = fs.get(i)[1].length() == 0 ? pkg : (fs.get(i)[1] + "," + pkg);
                                }
                            }
                        }
                        if (!found) fs.add(new String[]{name, pkg});
                        saveFolders(fs);
                        refreshDrawerIfOpen();
                        toast("已放入目录「" + name + "」");
                    }
                }).setNegativeButton("取消", null).show();
        hideImeUntilClick(dlg);
    }

    /** 把该应用移入已有目录。 */
    void moveAppToFolder(final String label, final String pkg, final String act) {
        final List<String[]> fs = loadFolders();
        if (fs.isEmpty()) { toast("还没有目录，请先「新建目录」"); return; }
        String[] items = new String[fs.size() + 1];
        items[0] = "＋ 新建目录…";
        for (int i = 0; i < fs.size(); i++) items[i + 1] = fs.get(i)[0];
        new DialogRemote.Builder(this).setTitle("移动到目录…").setItems(items, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) { newFolderWithApp(label, pkg, act); return; }
                String name = fs.get(w - 1)[0];
                List<String[]> cur = loadFolders();
                for (int i = 0; i < cur.size(); i++) {
                    String[] c = cur.get(i);
                    String list = c[1];
                    if (c[0].equals(name)) {
                        if (!("," + list + ",").contains("," + pkg + ",")) {
                            c[1] = list.length() == 0 ? pkg : (list + "," + pkg);
                        }
                    }
                }
                saveFolders(cur);
                refreshDrawerIfOpen();
                toast("已移入目录「" + name + "」");
            }
        }).setNegativeButton("取消", null).show();
    }

    void confirmUninstall(final String label, final String pkg) {
        new DialogRemote.Builder(this).setTitle("卸载 " + label)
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

    /** v80: 选应用（添加/更改用）—— 与抽屉同样的分批加载：先 20 个，余下后台补充。 */
    void pickAppFor(final int idx) {
        if (idx < 0 && tiles.size() >= MAX_TILES) { toast("桌面最多 " + MAX_TILES + " 个大图标"); return; }
        final List<ResolveInfo> ris = loadApps();
        if (ris.isEmpty()) { toast("未找到可启动的应用"); return; }

        final int pcols = 4;
        final int cellH = dp(88);
        final int gap = dp(10);
        final LinearLayout gridBox = new LinearLayout(this);
        gridBox.setOrientation(LinearLayout.VERTICAL);
        final ScrollView sv = new ScrollView(this);
        sv.addView(gridBox);

        final int[] loaded = new int[]{0};
        final boolean[] moreScheduled = new boolean[]{false};
        final Runnable[] addPage = new Runnable[1];
        addPage[0] = new Runnable() {
            public void run() {
                int total = ris.size();
                if (loaded[0] >= total) return;
                int end = Math.min(loaded[0] + DRAWER_PAGE, total);
                int k = loaded[0];
                while (k < end) {
                    int rowStart = k;
                    LinearLayout row = new LinearLayout(LauncherActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, cellH);
                    if (gridBox.getChildCount() > 0) rlp.topMargin = gap;
                    row.setLayoutParams(rlp);
                    for (int c = 0; c < pcols; c++) {
                        int i2 = rowStart + c;
                        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, cellH, 1f);
                        cp.leftMargin = c == 0 ? 0 : gap / 2;
                        cp.rightMargin = c == pcols - 1 ? 0 : gap / 2;
                        if (i2 < end) {
                            ResolveInfo ri = ris.get(i2);
                            final String lab = String.valueOf(ri.loadLabel(getPackageManager()));
                            final String pkg = ri.activityInfo.packageName;
                            Button b = appCellBtn(lab, pkg);
                            b.setOnClickListener(new View.OnClickListener() {
                                public void onClick(View v) { pickActivityFor(idx, lab, pkg); }
                            });
                            row.addView(b, cp);
                        } else {
                            row.addView(new View(LauncherActivity.this), cp);
                        }
                    }
                    gridBox.addView(row);
                    k += pcols;
                    if (k > end) break;
                }
                loaded[0] = end;
                if (loaded[0] < total && !moreScheduled[0]) {
                    moreScheduled[0] = true;
                    ui.postDelayed(new Runnable() { public void run() {
                        moreScheduled[0] = false;
                        addPage[0].run();
                    } }, 60L);
                }
            }
        };
        addPage[0].run();

        if (android.os.Build.VERSION.SDK_INT >= 23) {
            try {
                sv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                    public void onScrollChange(View v, int x, int y, int ox, int oy) {
                        try {
                            int max = Math.max(0, sv.getChildAt(0).getHeight() - sv.getHeight());
                            if (y >= max - dp(200) && loaded[0] < ris.size() && !moreScheduled[0]) {
                                moreScheduled[0] = true;
                                ui.postDelayed(new Runnable() { public void run() {
                                    moreScheduled[0] = false;
                                    addPage[0].run();
                                } }, 0L);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            } catch (Throwable ignored) {}
        }

        LinearLayout root2 = new LinearLayout(this);
        root2.setOrientation(LinearLayout.VERTICAL);
        root2.setPadding(dp(10), dp(8), dp(10), dp(6));
        int sh = getResources().getDisplayMetrics().heightPixels;
        root2.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (sh * 0.55)));
        AlertDialog adlg = new DialogRemote.Builder(this).setTitle("选择应用（第三方在前）").setView(root2)
                .setNegativeButton("取消", null).show();
        hideImeUntilClick(adlg);
    }

    /** v80: 选中应用后列出该应用所有可外部打开的页面；主页面默认选中，点击/确定直接生效并关闭。 */
    void pickActivityFor(final int idx, final String appLabel, final String pkg) {
        final List<ActivityInfo> acts = loadAppActivities(pkg);
        if (acts.isEmpty()) { toast("该应用没有可启动页面"); return; }

        final int cellH = dp(52);
        final int gap = dp(8);
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setClipChildren(false);
        final ScrollView sv = new ScrollView(this);
        sv.addView(listBox);

        final List<View> btns = new ArrayList<View>();
        for (int i = 0; i < acts.size(); i++) {
            final int k = i;
            String shortName = acts.get(i).name;
            if (shortName.startsWith(pkg + ".")) shortName = shortName.substring(pkg.length() + 1);
            String label = (i == 0 ? "★ " : "") + appLabel + " · " + shortName;
            final Button b = new Button(this);
            b.setText(label);
            b.setTextColor(0xFFFFFFFF);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            b.setFocusable(true);
            b.setFocusableInTouchMode(true);
            b.setBackgroundDrawable(roundBg(0xFF1F2937, 0xFF2DD4BF, dp(10)));
            fastTouch(b);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, cellH);
            if (i > 0) lp.topMargin = gap;
            listBox.addView(b, lp);
            btns.add(b);
        }

        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < btns.size(); i++) {
            final int k = i;
            btns.get(i).setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    applyAppChoice(idx, appLabel, pkg, acts.get(k).name);
                    try { if (holder[0] != null) holder[0].dismiss(); } catch (Throwable ignored) {}
                }
            });
        }

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(12), dp(8), dp(12), dp(4));
        int sh = getResources().getDisplayMetrics().heightPixels;
        wrap.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (sh * 0.5)));
        AlertDialog dlg = new DialogRemote.Builder(this).setTitle("选择启动页面（★=主页面）")
                .setView(wrap).setNegativeButton("取消", null).show();
        holder[0] = dlg;
        try { btns.get(0).requestFocus(); } catch (Throwable ignored) {}
    }

    void applyAppChoice(int idx, String appLabel, String pkg, String act) {
        if (idx < 0) {
            if (!canAddTile()) return;
            Tile t = new Tile();
            t.name = appLabel;
            t.pkg = pkg;
            t.act = act;
            t.autorun = false;
            tiles.add(t);
        } else if (idx < tiles.size()) {
            Tile t = tiles.get(idx);
            // v80: 自定义名称保留；若名字就是旧应用名（未自定义）则改用新应用名
            boolean custom = isCustomName(t);
            t.pkg = pkg;
            t.act = act;
            if (!custom) t.name = appLabel;
        }
        saveTiles();
        renderTiles();
    }

    /** v80: 判断大图标名称是否是用户自定义（不等于旧应用名即视为自定义）。 */
    boolean isCustomName(Tile t) {
        if (t.name == null || t.name.length() == 0) return false;
        try {
            if (t.pkg != null && t.pkg.length() > 0) {
                ApplicationInfo ai = getPackageManager().getApplicationInfo(t.pkg, 0);
                String appName = String.valueOf(getPackageManager().getApplicationLabel(ai));
                return !appName.equals(t.name);
            }
        } catch (Throwable ignored) {}
        return true;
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
            // v123: 桌面主页大图标不再预设 —— 首次安装为空（只显示「＋」由用户自行添加），清空后也不会再回填
            if (sp.getInt("tiles_no_preset", 0) == 0) sp.edit().putInt("tiles_no_preset", 1).commit();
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
        // v123: 升级场景 —— 老版本首次启动会自动把「点播 / 直播」两项写进 tiles。
        // 若检测到存的就是这两项原样预设（名称/包名/Activity 完全一致，且没设自动运行和自定义背景），清空一次；
        // 只迁移这一次（tiles_no_preset 标记），之后用户自己怎么加/删都按用户的结果保存。
        if (sp.getInt("tiles_no_preset", 0) == 0) {
            sp.edit().putInt("tiles_no_preset", 1).commit();
            if (isLegacyPreset(tiles)) {
                tiles.clear();
                saveTiles();
            }
        }
    }

    /** v123: 是否是老版本 loadTiles 自动写入的默认预设（点播 HomeActivity + 直播 LiveActivity，均指向 com.fongmi.android.tv）。 */
    boolean isLegacyPreset(List<Tile> list) {
        if (list == null || list.size() != 2) return false;
        Tile a = list.get(0), b = list.get(1);
        return "点播".equals(a.name) && "直播".equals(b.name)
                && "com.fongmi.android.tv".equals(a.pkg) && "com.fongmi.android.tv".equals(b.pkg)
                && "com.fongmi.android.tv.ui.activity.HomeActivity".equals(a.act)
                && "com.fongmi.android.tv.ui.activity.LiveActivity".equals(b.act)
                && !a.autorun && !b.autorun
                && (a.bg == null || a.bg.length() == 0)
                && (b.bg == null || b.bg.length() == 0);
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
    void loadPosterCache() {
        try {
            java.io.File dir = new java.io.File(getFilesDir(), "tile_poster");
            // v71: 不再内置海报 —— 老版本(<=70)缓存的 24 张内置图作废，清一次，改为联网重新下载
            // v115: 4.4 改用 B 站 HTTP 源、高版本豆瓣改走 https，缓存版本升到 115 强制重拉一次
            // v132: 4.4 旧 ranking 榜数据停更导致海报全是老图，升到 132 强制清掉旧缓存重拉一次
            if (sp != null && sp.getInt("poster_ver", 0) < POSTER_VER) {
                try {
                    java.io.File[] old = dir.listFiles();
                    if (old != null) for (java.io.File f : old) { try { f.delete(); } catch (Throwable ig) {} }
                } catch (Throwable ig) {}
                sp.edit().putInt("poster_ver", POSTER_VER).putLong("poster_at", 0L).commit();
                cacheInvalidated = true;
            }
            posterFiles.clear();
            if (!dir.isDirectory()) return;
            java.io.File[] fs = dir.listFiles();
            if (fs == null) return;
            java.util.List<String> names = new ArrayList<String>();
            for (java.io.File f : fs) {
                if (f.isFile() && f.length() > 4096 && f.getName().endsWith(".jpg")) names.add(f.getName());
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
    void ensurePosters() { ensurePosters(false); }

    /** v80/v117/v132: 海报缓存不足或超过有效期（3 天）时后台更新；
     *  主线程只做连接态快检，真实外网探测放在后台线程，避免 NetworkOnMainThreadException。 */
    void ensurePosters(final boolean force) {
        if (posterLoading) return;
        long savedAt = 0L;
        try { if (sp != null) savedAt = sp.getLong("poster_at", 0L); } catch (Throwable ignored) {}
        // v132: 缓存过期（3 天）即重拉，不再永久冻结在首次下载那天的海报
        boolean stale = savedAt <= 0L || (System.currentTimeMillis() - savedAt) > POSTER_TTL_MS;
        if (!force && !stale && posterFiles.size() >= Math.max(tiles.size(), 3)) return;
        final boolean doForce = force || stale;
        if (!isNetworkReady()) {
            L.i("海报: 网络未连接，等待网络后自动下载");
            waitNetworkThenPosters();
            return;
        }
        posterLoading = true;
        posterThread = new Thread(new Runnable() { public void run() {
            try {
                // v117: 后台线程做真实外网探测（连接态已通不代表 DHCP/DNS/外网已通）
                if (!isNetActuallyReady()) {
                    L.i("海报: 外网探测未通过，等待网络后自动下载");
                    waitNetworkThenPosters();
                    return;
                }
                // v74: 需要几张图由当前桌面大图标数量决定
                final int need = Math.max(tiles.size(), 3);
                // v115: API<=19 走 B 站 HTTP 明文源，高版本继续豆瓣
                final boolean kitkat = android.os.Build.VERSION.SDK_INT <= 19;
                final String[] sources = kitkat ? POSTER_URLS_KITKAT : POSTER_URLS;
                final String[] keys = kitkat ? POSTER_KEYS_KITKAT : POSTER_KEYS;
                final String pageReferer = kitkat ? "http://www.bilibili.com/" : "https://movie.douban.com/";
                final String imgReferer = kitkat ? "http://www.bilibili.com/" : "http://movie.douban.com/";
                int perType = (need + 2) / 3 + 1;   // 每类各取这么多，够交错铺满
                java.util.List<java.util.List<String>> all = new ArrayList<java.util.List<String>>();
                for (int si = 0; si < sources.length; si++) {
                    String u = sources[si];
                    try {
                        String body = httpGet(u, pageReferer, !kitkat);
                        java.util.List<String> one = parsePosterUrls(body, keys[si], kitkat, perType);
                        if (one.isEmpty()) L.i("海报: 列表为空 " + u);
                        all.add(one);
                    } catch (Throwable t) {
                        L.e("海报: 解析失败 " + u + " " + t);
                        all.add(new ArrayList<String>());
                    }
                }
                // v132: 主源全部为空时按平台换实时兜底源（4.4：全站总榜 rid=0 + 热门分页；高版本：B 站 HTTPS 当前投稿）
                boolean any = false;
                for (java.util.List<String> one : all) if (!one.isEmpty()) any = true;
                if (!any) {
                    String[] fb = kitkat ? POSTER_URLS_KITKAT_FALLBACK : POSTER_URLS_HTTPS_FALLBACK;
                    L.i("海报: 主源无结果，启用兜底源 " + fb.length + " 个");
                    for (String u : fb) {
                        try {
                            String body = httpGet(u, kitkat ? pageReferer : "https://www.bilibili.com/", !kitkat);
                            all.add(parsePosterUrls(body, "\"pic\":\"", kitkat, perType));
                        } catch (Throwable t) {
                            L.e("海报: 兜底解析失败 " + u + " " + t);
                            all.add(new ArrayList<String>());
                        }
                    }
                }
                // 交错：电影1、电视剧1、动漫1、电影2、电视剧2、动漫2 …（v74 改为 3 类）
                java.util.List<String> merged = new ArrayList<String>();
                for (int i = 0; i < perType; i++) {
                    for (int j = 0; j < all.size(); j++) {
                        if (i < all.get(j).size()) merged.add(all.get(j).get(i));
                    }
                }
                java.io.File dir = new java.io.File(getFilesDir(), "tile_poster");
                if (!dir.exists()) dir.mkdirs();
                int saved = 0;
                for (int i = 0; i < merged.size() && i < need; i++) {
                    java.io.File dst = new java.io.File(dir, String.format("%02d.jpg", i));
                    if (!doForce && dst.isFile() && dst.length() > 4096) { saved++; continue; }
                    String imgUrl = merged.get(i);
                    // v132: 兜底源是 B 站封面，Referer 必须用 B 站的，否则图床可能 403
                    String ref = imgUrl.indexOf("hdslb.com") >= 0
                            ? (kitkat ? "http://www.bilibili.com/" : "https://www.bilibili.com/") : imgReferer;
                    byte[] b = httpGetBytes(imgUrl, ref, 4 * 1024 * 1024, !kitkat);
                    if (b == null || b.length < 4096) continue;
                    // v132: 先写临时文件再改名，刷新失败时保留旧海报，不会整屏退回卡通底图
                    java.io.File tmp = new java.io.File(dir, String.format("%02d.jpg.tmp", i));
                    try {
                        java.io.FileOutputStream o = new java.io.FileOutputStream(tmp);
                        o.write(b); o.flush(); o.close();
                        if (dst.exists()) dst.delete();
                        if (!tmp.renameTo(dst)) { tmp.delete(); continue; }
                        saved++;
                    } catch (Throwable t) {
                        try { tmp.delete(); } catch (Throwable ig) {}
                        L.w("海报写盘失败 " + dst.getName() + ": " + t);
                    }
                }
                if (doForce) {
                    // 清掉上次多出来的旧海报与残留临时文件，避免错位循环
                    java.io.File[] leftovers = dir.listFiles();
                    if (leftovers != null) {
                        for (java.io.File f : leftovers) {
                            String nm = f.getName();
                            if (nm.endsWith(".tmp")) { try { f.delete(); } catch (Throwable ig) {} continue; }
                            if (!nm.endsWith(".jpg")) continue;
                            try {
                                int idx = Integer.parseInt(nm.substring(0, nm.length() - 4));
                                if (idx >= need) f.delete();
                            } catch (Throwable ig) {}
                        }
                    }
                }
                L.i("海报下载: 候选 " + merged.size() + " 张，成功 " + saved + (doForce ? "（刷新）" : ""));
                if (sp != null) {
                    // 成功：记录本次刷新时间；全失败：推迟 1 分钟重试，避免无结果时 3~5 秒死循环重拉
                    long mark = saved > 0 ? System.currentTimeMillis()
                            : (System.currentTimeMillis() - POSTER_TTL_MS + 60 * 1000L);
                    sp.edit().putLong("poster_at", mark).commit();
                }
                runOnUiThread(new Runnable() { public void run() {
                    loadPosterCache();
                    renderTiles();
                } });
                // v116: 一张都没拿到 → 多半是开机时外网/DNS 尚未真正通，重新挂起等待
                if (saved == 0) waitNetworkThenPosters();
            } catch (Throwable t) {
                L.e("海报下载异常: " + t);
                waitNetworkThenPosters();
            } finally {
                posterLoading = false;
            }
        } });
        posterThread.start();
    }

    /** v132: 从接口 JSON 文本里按 key 抽取封面地址；4.4 把 https 封面降为 http（hdslb 图床两种都通）。 */
    java.util.List<String> parsePosterUrls(String body, String key, boolean kitkat, int limit) {
        java.util.List<String> out = new ArrayList<String>();
        if (body == null || body.length() == 0 || key == null) return out;
        int from = 0;
        while (out.size() < limit) {
            int k = body.indexOf(key, from);
            if (k < 0) break;
            int e = body.indexOf('"', k + key.length());
            if (e < 0) break;
            String url = body.substring(k + key.length(), e).replace("\\/", "/");
            from = e + 1;
            if (kitkat && url.startsWith("https://")) url = "http://" + url.substring(8);
            if (kitkat ? !url.startsWith("http://") : !url.startsWith("http")) continue;
            if (url.endsWith(".gif")) continue;
            out.add(url);
        }
        return out;
    }

    /** v80: 当前是否有可用网络（WIFI/移动网络已连接）。 */
    boolean isNetworkReady() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) { return false; }
    }

    /** v117: 真实外网可达探测 —— 仅在 posterThread 后台线程调用（主线程调用会抛
     *  NetworkOnMainThreadException）。复用实际下载链路，最多取 4096 字节即断开。 */
    boolean isNetActuallyReady() {
        if (!isNetworkReady()) return false;
        final boolean kitkat = android.os.Build.VERSION.SDK_INT <= 19;
        // v132: 探测地址同步换成实时源（4.4：B 站 newlist；高版本：豆瓣 https）
        String probe = kitkat
                ? "http://api.bilibili.com/x/web-interface/newlist?rid=23&ps=1&pn=1"
                : "https://movie.douban.com/j/search_subjects?type=movie&tag=%E7%83%AD%E9%97%A8&page_limit=1&page_start=0";
        try {
            byte[] b = httpGetBytes(probe,
                    kitkat ? "http://www.bilibili.com/" : "https://movie.douban.com/",
                    4096, !kitkat);
            return b != null && b.length > 0;
        } catch (Throwable t) { return false; }
    }

    /** v80/v117: 无网络时挂起监听，主线程只查连接态；真实探测交给 posterThread。 */
    void waitNetworkThenPosters() {
        if (netWaitRunning) return;
        netWaitRunning = true;
        final android.os.Handler h = ui;
        final Runnable[] tick = new Runnable[1];
        tick[0] = new Runnable() { public void run() {
            if (posterLoading) { if (h != null) h.postDelayed(tick[0], 5000L); return; }
            if (posterFiles.size() >= Math.max(tiles.size(), 3)) { netWaitRunning = false; return; }
            if (isNetworkReady()) {
                netWaitRunning = false;
                // v132: 不再强制 true —— 失败后按 poster_at 的 1 分钟重试间隔走，避免无结果时反复猛拉接口
                ensurePosters(false);
                return;
            }
            if (h != null) h.postDelayed(tick[0], 5000L);
        } };
        if (h != null) h.postDelayed(tick[0], 3000L);
        else netWaitRunning = false;
    }

    String httpGet(String url, String referer) throws java.io.IOException {
        return httpGet(url, referer, true);
    }

    String httpGet(String url, String referer, boolean allowHttpsRedirect) throws java.io.IOException {
        byte[] b = httpGetBytes(url, referer, 512 * 1024, allowHttpsRedirect);
        return b == null ? null : new String(b, "UTF-8");
    }

    byte[] httpGetBytes(String url, String referer, int max) throws java.io.IOException {
        return httpGetBytes(url, referer, max, true);
    }

    byte[] httpGetBytes(String url, String referer, int max, boolean allowHttpsRedirect) throws java.io.IOException {
        // v69: 手动跟随重定向（Java 的 setInstanceFollowRedirects 不跟随 http→https 的 301/307）
        String cur = url;
        for (int hop = 0; hop < 6; hop++) {
            // v85: TLS 兼容 —— Android 4.4 默认不启用 TLS1.2、系统 CA 也没有 DigiCert 根，
            // 豆瓣 https 握手必失败 → 海报「候选 0 张」。这里强制 TLS1.2 并放行证书校验。
            java.net.URLConnection uc0 = new java.net.URL(cur).openConnection();
            if (uc0 instanceof javax.net.ssl.HttpsURLConnection) {
                try {
                    javax.net.ssl.HttpsURLConnection hc0 = (javax.net.ssl.HttpsURLConnection) uc0;
                    javax.net.ssl.SSLSocketFactory sf = tlsAnyFactory();
                    if (sf != null) hc0.setSSLSocketFactory(sf);
                    hc0.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                        public boolean verify(String hostname, javax.net.ssl.SSLSession session) { return true; }
                    });
                } catch (Throwable ignored) {}
            }
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) uc0;
            c.setConnectTimeout(9000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);
            // v115: B 站排行榜对 Chrome 完整 UA 偶发 -352 风控，简单 UA 稳定返回 200
            c.setRequestProperty("User-Agent", cur.contains("api.bilibili.com") ? "Mozilla/5.0"
                    : "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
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
                // v116: 4.4 的 TLS 栈握不上现代 HTTPS 套件，拒绝 http→https 重定向，
                // 避免被 B 站部分端点的 307 带进必然失败的握手；让调用方换源而不是卡死
                if (!allowHttpsRedirect && cur.startsWith("http://") && loc.startsWith("https://")) {
                    L.i("海报/拒绝跳转到HTTPS " + cur + " -> " + loc);
                    return null;
                }
                cur = loc;
                continue;
            }
            if (code / 100 != 2) {
                L.i("海报/HTTP " + code + " " + cur);
                try { c.disconnect(); } catch (Throwable ignored) {}
                return null;
            }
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

    // v85: 旧系统 TLS 兼容工厂 —— 信任所有证书 + 强制开启 TLSv1.2
    private static javax.net.ssl.SSLSocketFactory tlsAnyFactory() {
        try {
            javax.net.ssl.TrustManager[] tm = new javax.net.ssl.TrustManager[]{
                    new javax.net.ssl.X509TrustManager() {
                        public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                            return new java.security.cert.X509Certificate[0];
                        }
                        public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) {}
                        public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) {}
                    }
            };
            javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLS");
            sc.init(null, tm, new java.security.SecureRandom());
            final javax.net.ssl.SSLSocketFactory base = sc.getSocketFactory();
            return new javax.net.ssl.SSLSocketFactory() {
                private java.net.Socket tune(java.net.Socket s) {
                    if (s instanceof javax.net.ssl.SSLSocket) {
                        try {
                            javax.net.ssl.SSLSocket ss = (javax.net.ssl.SSLSocket) s;
                            String[] sup = ss.getSupportedProtocols();
                            java.util.List<String> pick = new java.util.ArrayList<String>();
                            for (int i = 0; i < sup.length; i++) {
                                if ("TLSv1.2".equals(sup[i]) || "TLSv1.1".equals(sup[i]) || "TLSv1".equals(sup[i]))
                                    pick.add(sup[i]);
                            }
                            if (!pick.isEmpty()) ss.setEnabledProtocols(pick.toArray(new String[0]));
                        } catch (Throwable ignored) {}
                    }
                    return s;
                }
                public String[] getDefaultCipherSuites() { return base.getDefaultCipherSuites(); }
                public String[] getSupportedCipherSuites() { return base.getSupportedCipherSuites(); }
                public java.net.Socket createSocket(java.net.Socket s, String h, int p, boolean autoClose) throws java.io.IOException {
                    return tune(base.createSocket(s, h, p, autoClose));
                }
                public java.net.Socket createSocket(String h, int p) throws java.io.IOException {
                    return tune(base.createSocket(h, p));
                }
                public java.net.Socket createSocket(String h, int p, java.net.InetAddress la, int lp) throws java.io.IOException {
                    return tune(base.createSocket(h, p, la, lp));
                }
                public java.net.Socket createSocket(java.net.InetAddress h, int p) throws java.io.IOException {
                    return tune(base.createSocket(h, p));
                }
                public java.net.Socket createSocket(java.net.InetAddress h, int p, java.net.InetAddress la, int lp) throws java.io.IOException {
                    return tune(base.createSocket(h, p, la, lp));
                }
            };
        } catch (Throwable t) {
            return null;
        }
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
