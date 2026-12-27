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
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;

/** ht 桌面：作为系统默认桌面；大按钮（默认点播/直播）+ 右上角 ht-server 弹窗入口。 */
public class LauncherActivity extends Activity {

    static class Tile {
        String name;
        String pkg;
        String act;
        boolean autorun;
    }

    final List<Tile> tiles = new ArrayList<Tile>();
    LinearLayout tilesRow;
    TextView clockTv;
    SharedPreferences sp;
    final Handler ui = new Handler(Looper.getMainLooper());
    boolean autoDone = false;

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = getSharedPreferences("ht_launcher", MODE_PRIVATE);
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
        // 默认桌面：Back 不做任何事（或呼出 ht-server 弹窗）
    }

    final Runnable clockRunnable = new Runnable() {
        public void run() {
            updateClock();
            ui.postDelayed(this, 30000L);
        }
    };

    void updateClock() {
        if (clockTv != null) clockTv.setText(new SimpleDateFormat("HH:mm").format(new Date()));
    }

    final Runnable autoRunRunnable = new Runnable() {
        public void run() {
            if (autoDone) return;
            autoDone = true;
            long last = sp.getLong("autorun_at", 0L);
            if (System.currentTimeMillis() - last < 60000L) return;
            sp.edit().putLong("autorun_at", System.currentTimeMillis()).commit();
            final List<Integer> ids = new ArrayList<Integer>();
            for (int i = 0; i < tiles.size(); i++) {
                if (tiles.get(i).autorun) ids.add(Integer.valueOf(i));
            }
            for (int k = 0; k < ids.size(); k++) {
                final int idx = ids.get(k).intValue();
                ui.postDelayed(new Runnable() {
                    public void run() { launchTile(idx); }
                }, 1200L + k * 900L);
            }
        }
    };

    void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0B1220);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(24), dp(16), dp(24), dp(8));

        TextView title = new TextView(this);
        title.setText("ht 桌面");
        title.setTextColor(0xFFE8EDF5);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        clockTv = new TextView(this);
        clockTv.setTextColor(0xFF9CA3AF);
        clockTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        clockTv.setPadding(dp(12), 0, dp(18), 0);

        Button serverBtn = smallBtn("ht-server");
        serverBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(LauncherActivity.this, PanelActivity.class));
            }
        });

        top.addView(title);
        top.addView(clockTv);
        top.addView(serverBtn);
        root.addView(top, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        tilesRow = new LinearLayout(this);
        tilesRow.setOrientation(LinearLayout.HORIZONTAL);
        tilesRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        tlp.setMargins(dp(20), dp(10), dp(20), dp(10));
        root.addView(tilesRow, tlp);

        TextView hint = new TextView(this);
        hint.setText("确认键 = 打开应用 · 长按 = 菜单（改名 / 换应用 / 桌面启动时运行 / 删除）");
        hint.setTextColor(0xFF6B7280);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, 0, 0, dp(16));
        root.addView(hint, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        renderTiles();
        updateClock();
    }

    void renderTiles() {
        tilesRow.removeAllViews();
        for (int i = 0; i < tiles.size(); i++) {
            final int idx = i;
            Tile t = tiles.get(i);
            Button b = tileBtn(t.name == null ? "" : t.name, false);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { launchTile(idx); }
            });
            b.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) { tileMenu(idx); return true; }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(210), 1f);
            p.setMargins(dp(10), 0, dp(10), 0);
            tilesRow.addView(b, p);
            if (i == 0) b.requestFocus();
        }
        Button add = tileBtn("＋ 添加", true);
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickAppFor(-1); }
        });
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, dp(210), 1f);
        ap.setMargins(dp(10), 0, dp(10), 0);
        tilesRow.addView(add, ap);
    }

    Button tileBtn(String label, boolean accent) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setBackgroundDrawable(roundBg(accent ? 0xFF0EA5A4 : 0xFF1F2937, accent ? 0xFF14B8A6 : 0xFF3B82F6));
        return b;
    }

    Button smallBtn(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        b.setBackgroundDrawable(roundBg(0xFF1F2937, 0xFF3B82F6));
        return b;
    }

    StateListDrawable roundBg(int normal, int focus) {
        StateListDrawable sd = new StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_focused}, round(focus));
        sd.addState(new int[]{android.R.attr.state_pressed}, round(focus));
        sd.addState(new int[]{}, round(normal));
        return sd;
    }

    GradientDrawable round(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        return g;
    }

    void launchTile(int idx) {
        if (idx < 0 || idx >= tiles.size()) return;
        Tile t = tiles.get(idx);
        if (t.pkg == null || t.pkg.length() == 0) { toast("未设置应用"); return; }
        try {
            Intent i;
            if (t.act != null && t.act.length() > 0) {
                i = new Intent();
                i.setComponent(new ComponentName(t.pkg, t.act));
            } else {
                i = new Intent(Intent.ACTION_MAIN);
                i.addCategory(Intent.CATEGORY_LAUNCHER);
                i.setPackage(t.pkg);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ex) {
            toast("打开失败：" + t.name + "（应用未安装？）");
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
                        t.name = s.length() > 0 ? s : t.name;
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
            String lab = String.valueOf(ri.loadLabel(getPackageManager()));
            labels[i] = lab + "\n" + ri.activityInfo.packageName;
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
