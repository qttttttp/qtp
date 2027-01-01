package com.htserver;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;

import java.util.ArrayList;
import java.util.List;

/**
 * v121: AlertDialog 遥控适配（方向键 / 确认 / 返回 + ht遥控文字输入）。
 *
 * <p>为什么必须单独适配：AlertDialog 是独立 Window，Activity.dispatchKeyEvent 收不到它的
 * 按键；且触摸模式下弹窗里的 Button 默认不可聚焦，物理遥控的方向键和确认键全无响应。
 * 广播协议配置这类带输入框的弹窗，输入框也不在 Activity 窗口里，导致
 * MainActivity.appendOwnInput / setOwnInput 找不到焦点框。
 *
 * <p>做法：统一经 {@link #show(AlertDialog.Builder)} 显示弹窗，在 DecorView 上接管按键：
 * 列表弹窗交给 ListView 原生 Dpad 导航并在确认键触发 performItemClick；
 * 按钮/输入框弹窗按屏幕坐标在可见控件间移动焦点，确认键 performClick；
 * 返回键直接 cancel 当前弹窗。同时登记当前 EditText 供 ~输入~ / ~设输入~ 直写。
 */
public final class DialogRemote {
    /** 当前弹窗中已登记的输入框（供 MainActivity.ownFocusedEdit 直写）。 */
    public static EditText activeEdit;
    /** 当前显示的弹窗（供 Activity.dispatchKeyEvent 兜底转发）。 */
    public static AlertDialog activeDialog;

    private DialogRemote() {}

    /** 直接替换 new AlertDialog.Builder(...) 即可，show() 自动挂上遥控适配。 */
    public static class Builder extends AlertDialog.Builder {
        public Builder(android.content.Context ctx) { super(ctx); }
        @Override public AlertDialog show() { return DialogRemote.show(this); }
    }

    /** 统一显示入口：创建、挂遥控适配、登记生命周期。 */
    public static AlertDialog show(AlertDialog.Builder b) {
        final AlertDialog d = b.create();
        activeDialog = d;
        d.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface di) {
                if (activeDialog == d) activeDialog = null;
                if (activeEdit != null && !activeEdit.isShown()) activeEdit = null;
            }
        });
        d.show();
        // 用 decor.post 而非 setOnShowListener：避免覆盖调用方自己设置的 OnShowListener，
        // 且此时控件已完成布局，collect 能拿到真实宽高与屏幕坐标
        if (d.getWindow() != null) {
            d.getWindow().getDecorView().post(new Runnable() {
                @Override public void run() {
                    if (activeDialog == d && d.isShowing()) attach(d);
                }
            });
        }
        return d;
    }

    /** 当前是否有弹窗在显示（Activity 侧按键转发守卫）。 */
    public static boolean isShowing() {
        return activeDialog != null && activeDialog.isShowing();
    }

    /** 把按键转发给当前弹窗窗口（兜底：事件落到 Activity 而非 Dialog 时）。 */
    public static boolean forwardKey(int kc, KeyEvent e) {
        AlertDialog d = activeDialog;
        if (d == null || !d.isShowing() || d.getWindow() == null) return false;
        try {
            return d.getWindow().getDecorView().dispatchKeyEvent(e);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void attach(final AlertDialog d) {
        if (d.getWindow() == null) return;
        activeEdit = null; // 清掉上一个弹窗残留的输入框引用
        final View decor = d.getWindow().getDecorView();
        final ListView lv = findListView(decor);
        final List<View> nav = new ArrayList<View>();
        if (lv == null || lv.getAdapter() == null || lv.getAdapter().getCount() == 0) {
            collect(decor, nav);
            for (int i = 0; i < nav.size(); i++) {
                View v = nav.get(i);
                if (v instanceof Button) {
                    // 触摸模式下 Button 默认不聚焦，强制打开以保持遥控器可用
                    v.setFocusable(true);
                    v.setFocusableInTouchMode(true);
                } else if (v instanceof EditText) {
                    final EditText et = (EditText) v;
                    et.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                        @Override public void onFocusChange(View vv, boolean hasFocus) {
                            if (hasFocus) activeEdit = et;
                            else if (activeEdit == et) activeEdit = null;
                        }
                    });
                    if (activeEdit == null) activeEdit = et;
                }
            }
        } else {
            // 列表弹窗：让 ListView 自己接管上下焦点与选中高亮
            lv.setFocusable(true);
            lv.setFocusableInTouchMode(true);
        }

        decor.setOnKeyListener(new View.OnKeyListener() {
            @Override public boolean onKey(View v, int kc, KeyEvent e) {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_BACK) {
                    if (d.isShowing()) { d.cancel(); return true; }
                    return false;
                }
                if (!isNavKey(kc)) return false;
                return handleKey(d, kc);
            }
        });

        // 初始焦点：列表弹窗给 ListView；其余优先第一个 EditText（打开即可输入），再给第一个 Button
        decor.post(new Runnable() {
            @Override public void run() {
                if (!d.isShowing()) return;
                if (lv != null && lv.getVisibility() == View.VISIBLE
                        && lv.getAdapter() != null && lv.getAdapter().getCount() > 0) {
                    lv.requestFocus();
                    return;
                }
                List<View> items = new ArrayList<View>();
                collect(decor, items);
                View firstEdit = null, firstBtn = null;
                for (int i = 0; i < items.size(); i++) {
                    View v = items.get(i);
                    if (v instanceof EditText && firstEdit == null) firstEdit = v;
                    else if (v instanceof Button && firstBtn == null) firstBtn = v;
                }
                View target = firstEdit != null ? firstEdit : firstBtn;
                if (target != null) {
                    target.setFocusable(true);
                    target.setFocusableInTouchMode(true);
                    target.requestFocus();
                }
            }
        });
    }

    private static boolean handleKey(AlertDialog d, int kc) {
        View decor = d.getWindow() == null ? null : d.getWindow().getDecorView();
        if (decor == null) return false;
        final boolean enter = kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER;

        // 列表弹窗（setItems / setSingleChoiceItems / setMultiChoiceItems）
        ListView lv = findListView(decor);
        if (lv != null && lv.getVisibility() == View.VISIBLE
                && lv.getAdapter() != null && lv.getAdapter().getCount() > 0) {
            if (enter) {
                int pos = lv.getSelectedItemPosition();
                if (pos < 0) pos = lv.getFirstVisiblePosition();
                if (pos >= 0 && pos < lv.getAdapter().getCount()) {
                    View child = lv.getChildAt(pos - lv.getFirstVisiblePosition());
                    lv.performItemClick(child != null ? child : lv, pos, lv.getAdapter().getItemId(pos));
                    return true;
                }
            }
            return false; // 上下键交给 ListView 原生导航
        }

        List<View> items = new ArrayList<View>();
        collect(decor, items);
        if (items.isEmpty()) return false;
        View cf = decor.findFocus();
        if (cf == null) cf = d.getCurrentFocus();

        if (enter) {
            if (cf instanceof EditText) return false; // 输入框内放行，保留光标与输入法
            if (cf instanceof Button) {
                cf.performClick();
                return true;
            }
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i) instanceof Button) {
                    items.get(i).setFocusable(true);
                    items.get(i).setFocusableInTouchMode(true);
                    items.get(i).requestFocus();
                    return true;
                }
            }
            items.get(0).requestFocus();
            return true;
        }
        // 输入框内左右键留给光标移动；上下键可把焦点移出到按钮
        if (cf instanceof EditText && (kc == KeyEvent.KEYCODE_DPAD_LEFT
                || kc == KeyEvent.KEYCODE_DPAD_RIGHT)) return false;

        int ccx = -1, ccy = -1;
        if (cf != null && cf.getWidth() > 0 && cf.getHeight() > 0) {
            int[] cl = new int[2];
            cf.getLocationOnScreen(cl);
            ccx = cl[0] + cf.getWidth() / 2;
            ccy = cl[1] + cf.getHeight() / 2;
        }
        if (ccx < 0) {
            items.get(0).setFocusable(true);
            items.get(0).setFocusableInTouchMode(true);
            items.get(0).requestFocus();
            return true;
        }
        int best = -1;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < items.size(); i++) {
            View v = items.get(i);
            if (v == cf) continue;
            int[] l = new int[2];
            v.getLocationOnScreen(l);
            int vx = l[0] + v.getWidth() / 2;
            int vy = l[1] + v.getHeight() / 2;
            int dx = vx - ccx, dy = vy - ccy;
            boolean ok;
            double primary, secondary;
            if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                ok = dx > 20 && Math.abs(dy) < Math.abs(dx) * 2;
                primary = dx; secondary = Math.abs(dy);
            } else if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                ok = dx < -20 && Math.abs(dy) < Math.abs(dx) * 2;
                primary = -dx; secondary = Math.abs(dy);
            } else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                ok = dy > 15 && Math.abs(dx) < Math.abs(dy) * 3;
                primary = dy; secondary = Math.abs(dx);
            } else {
                ok = dy < -15 && Math.abs(dx) < Math.abs(dy) * 3;
                primary = -dy; secondary = Math.abs(dx);
            }
            if (!ok) continue;
            double score = primary + secondary * 0.5;
            if (score < bestScore) { bestScore = score; best = i; }
        }
        if (best >= 0) {
            View target = items.get(best);
            target.setFocusable(true);
            target.setFocusableInTouchMode(true);
            target.requestFocus();
        }
        return true; // 到边界也吞掉，防止穿透操作主界面按钮
    }

    private static boolean isNavKey(int kc) {
        return kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN
                || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT
                || kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER;
    }

    private static ListView findListView(View root) {
        if (root instanceof ListView) return (ListView) root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                ListView found = findListView(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void collect(View v, List<View> out) {
        if (v == null || out.size() > 120) return;
        if (v.isShown() && v.getWidth() > 0 && v.getHeight() > 0
                && ((v instanceof Button) || (v instanceof EditText))) {
            out.add(v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }
}
