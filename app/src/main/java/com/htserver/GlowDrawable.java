package com.htserver;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * v68: 沙发桌面风格「纯发光阴影」背景。
 * 焦点/按下时只用 setShadowLayer 做模糊外发光（不画任何清晰边框线），
 * 叠加两层柔光形成由内到外逐渐消散的光晕。
 */
public class GlowDrawable extends Drawable {
    private final float radius;
    private final float d;
    private final int fillColor;
    private final int glowColor;
    private final boolean active;
    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();

    public GlowDrawable(float radiusDp, int fillColor, int glowColor, float density, boolean active) {
        this.radius = radiusDp * density;
        this.d = density;
        this.fillColor = fillColor;
        this.glowColor = glowColor;
        this.active = active;
        fillP.setStyle(Paint.Style.FILL);
        glowP.setStyle(Paint.Style.STROKE);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;
        if (fillColor != 0) {
            fillP.setColor(fillColor);
            rf.set(b.left, b.top, b.right, b.bottom);
            canvas.drawRoundRect(rf, radius, radius, fillP);
        }
        if (active) drawGlowOnly(canvas);
    }

    /** 只画发光（供需要把光画在子视图之上的场景，如大图标）。 */
    public void drawGlowOnly(Canvas canvas) {
        if (!active) return;
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;
        int base = glowColor & 0x00FFFFFF;

        // 外层大面积柔光：描边本身几乎透明，靠阴影图层晕开（绝不出现硬边框）
        float inset = d * 1.6f;
        rf.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
        glowP.setStrokeWidth(d * 1.0f);
        glowP.setColor((0x33 << 24) | base);
        glowP.setShadowLayer(d * 10f, 0f, 0f, (0xFF << 24) | base);
        canvas.drawRoundRect(rf, Math.max(1f, radius - inset * 0.5f), Math.max(1f, radius - inset * 0.5f), glowP);

        // 内层紧一点的高亮光晕，增加层次
        float in2 = d * 2.6f;
        rf.set(b.left + in2, b.top + in2, b.right - in2, b.bottom - in2);
        glowP.setStrokeWidth(d * 1.2f);
        glowP.setColor((0x22 << 24) | base);
        glowP.setShadowLayer(d * 14f, 0f, 0f, (0xAA << 24) | base);
        canvas.drawRoundRect(rf, Math.max(1f, radius - in2 * 0.5f), Math.max(1f, radius - in2 * 0.5f), glowP);

        glowP.clearShadowLayer();
    }

    @Override public void setAlpha(int alpha) {
        fillP.setAlpha(alpha);
        glowP.setAlpha(alpha);
    }

    @Override public void setColorFilter(ColorFilter cf) {
        fillP.setColorFilter(cf);
        glowP.setColorFilter(cf);
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
