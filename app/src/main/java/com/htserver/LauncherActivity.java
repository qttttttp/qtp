package com.htserver;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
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

/** ht 桌面（参考 OneTV 首页）：无顶栏标题，顶部为可折叠时钟架 + 可滚动的应用大图标网格；底部上滑弹出应用抽屉。 */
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
    LinearLayout header;
    LinearLayout drawer;      // 上滑出来的应用抽屉
    ScrollView drawerScroll;
    TextView clockTv, dateTv;
    boolean autoDone = false;
    int cols = 4;
    int tileH, tileGap;
    int collapsePx;
    float touchDownY;
    boolean dragging;
    float lastVel;
    long lastMoveAt;
    int lastY;
    int panelH;

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = getSharedPreferences("ht_launcher", MODE_PRIVATE);
        tileH = dp(150);
        tileGap = dp(14);
        collapsePx = dp(320);
        try { getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); } catch (Throwable ignored) {}
        loadTiles();
        buildUi();
        enterImmersive();
        ui.postDelayed(autoRunRunnable, 800L);
        ui.post(clockRunnable);
    }

    private void enterImmersive() {
        try {
            android.view.Window w = getWindow();
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.hide(android.view.WindowInsets.Type.statusBars()
                            | android.view.WindowInsets.Type.navigationBars());
                    c.setSystemBarsBehavior(
                            android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                w.getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        enterImmersive();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersive();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(autoRunRunnable);
        ui.removeCallbacks(clockRunnable);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (drawer != null && drawer.getVisibility() == View.VISIBLE) { closeDrawer(); return; }
        // 默认桌面：不退出
    }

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

    // ------------------------------------------------------------ UI

    void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0B1220);

        scroll = new ScrollView(this) {
            @Override
            protected void onScrollChanged(int l, int t, int oldl, int oldt) {
                super.onScrollChanged(l, t, oldl, oldt);
                applyShelf(t);
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(28), 0, dp(28), dp(30));

        // 顶部时钟架（随下滑折叠）
        header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.CENTER);
        header.setPadding(0, dp(36), 0, dp(18));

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

        LinearLayout headButtons = new LinearLayout(this);
        headButtons.setOrientation(LinearLayout.HORIZONTAL);
        headButtons.setGravity(Gravity.CENTER);
        headButtons.setPadding(0, dp(12), 0, 0);
        Button serverBtn = smallBtn("ht-server");
        serverBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(LauncherActivity.this, PanelActivity.class));
            }
        });
        Button appsBtn = smallBtn("应用");
        appsBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openDrawer(); }
        });
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        sbp.leftMargin = dp(6); sbp.rightMargin = dp(6);
        headButtons.addView(serverBtn, sbp);
        headButtons.addView(appsBtn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)));

        header.addView(clockTv);
        header.addView(dateTv);
        header.addView(headButtons);
        content.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        content.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        scroll.addView(content);
        root.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 上滑应用抽屉（从底部升起）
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
        Button dClose = smallBtn("关闭");
        dClose.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { closeDrawer(); } });
        Button dServer = smallBtn("ht-server");
        dServer.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(LauncherActivity.this, PanelActivity.class)); }
        });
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
        drawer.setTranslationY(panelH);
        drawer.setVisibility(View.GONE);

        // 上滑手势：整屏监听，向上拉超过阈值就开抽屉
        root.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    touchDownY = e.getY();
                    dragging = false;
                    lastY = (int) e.getY();
                    lastMoveAt = e.getEventTime();
                    lastVel = 0f;
                } else if (a == MotionEvent.ACTION_MOVE) {
                    int y = (int) e.getY();
                    long t = e.getEventTime();
                    long dt = t - lastMoveAt;
                    if (dt > 0) lastVel = (lastY - y) / (float) dt * 1000f;
                    lastY = y; lastMoveAt = t;
                    if (touchDownY - e.getY() > dp(90)) dragging = true;
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    if (dragging && touchDownY - e.getY() > dp(120)) openDrawer();
                    dragging = false;
                }
                return false;
            }
        });

        setContentView(root);
        renderTiles();
        updateClock();
    }

    void applyShelf(int scrollY) {
        float frac = Math.min(1f, Math.max(0f, scrollY / (float) collapsePx));
        float alpha = Math.min(1f, Math.max(0f, 1f - 1.6f * frac));
        header.setAlpha(alpha);
        header.setTranslationY(-scrollY * 0.45f);
    }

    void renderTiles() {
        grid.removeAllViews();
        List<View> all = new ArrayList<View>();
        for (int i = 0; i < tiles.size(); i++) {
            final int idx = i;
            Tile t = tiles.get(i);
            Button b = tileBtn(t.name == null ? "" : t.name, false, 22);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { launchTile(idx); }
            });
            b.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) { tileMenu(idx); return true; }
            });
            all.add(b);
        }
        Button add = tileBtn("＋", true, 30);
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
                else {
                    View sp = new View(this);
                    row.addView(sp, cp);
                }
            }
            grid.addView(row);
        }
        if (n > 0) all.get(0).requestFocus();
    }

    Button tileBtn(String label, boolean accent, int sp2) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp2);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(false);
        b.setMaxLines(2);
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

    // ------------------------------------------------------------ 抽屉

    void openDrawer() {
        fillDrawer();
        drawer.setVisibility(View.VISIBLE);
        drawer.setTranslationY(panelH);
        drawer.animate().translationY(0f).setDuration(220L).start();
    }

    void closeDrawer() {
        drawer.animate().translationY(panelH).setDuration(180L).start();
        ui.postDelayed(new Runnable() {
            public void run() { if (drawer != null) drawer.setVisibility(View.GONE); }
        }, 190L);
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
                    Button b = new Button(this);
                    b.setText(label);
                    b.setTextColor(0xFFFFFFFF);
                    b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                    b.setAllCaps(false);
                    b.setSingleLine(true);
                    b.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    b.setGravity(Gravity.CENTER);
                    b.setPadding(dp(6), dp(6), dp(6), dp(6));
                    b.setFocusable(true);
                    b.setFocusableInTouchMode(true);
                    b.setBackgroundDrawable(roundBg(0xFF1F2937, 0xFF3B82F6, dp(12)));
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
                else if (w == 2) {
                    t.autorun = !t.autorun;
                    saveTiles();
                    toast("桌面启动时运行：" + (t.autorun ? "开" : "关"));
                } else if (w == 3) {
                    tiles.remove(idx);
                    saveTiles();
                    renderTiles();
                }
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

    void pickAppFor(final int idx) {
        final List<ResolveInfo> ris = loadApps();
        if (ris.isEmpty()) { toast("未找到可启动的应用"); return; }
        final String[] labels = new String[ris.size()];
        for (int i = 0; i < ris.size(); i++) {
            ResolveInfo ri = ris.get(i);
            labels[i] = String.valueOf(ri.loadLabel(getPackageManager())) + "\n" + ri.activityInfo.packageName;
        }
        new AlertDialog.Builder(this).setTitle("选择应用").setItems(labels, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                ResolveInfo ri = ris.get(w);
                String label = String.valueOf(ri.loadLabel(getPackageManager()));
                if (idx < 0) {
                    Tile t = new Tile();
                    t.name = label;
                    t.pkg = ri.activityInfo.packageName;
                    t.act = ri.activityInfo.name;
                    t.autorun = false;
                    tiles.add(t);
                } else if (idx < tiles.size()) {
                    Tile t = tiles.get(idx);
                    t.pkg = ri.activityInfo.packageName;
                    t.act = ri.activityInfo.name;
                }
                saveTiles();
                renderTiles();
            }
        }).setNegativeButton("取消", null).show();
    }

    List<ResolveInfo> loadApps() {
        Intent main = new Intent(Intent.ACTION_MAIN, null);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> ris = getPackageManager().queryIntentActivities(main, 0);
        Collections.sort(ris, new Comparator<ResolveInfo>() {
            public int compare(ResolveInfo a, ResolveInfo b) {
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
}
