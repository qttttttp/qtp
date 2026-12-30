package com.htserver;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * v80: 统一为「主页大图标」同款青绿雾光（内外双向渐淡，与 RoundedBox 一致）。
 * 保留原有 draw()/drawGlowOnly() 结构，仅把配色统一成青绿，避免按钮再出现旧蓝色。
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

    /** 大图标同款青绿配色 */
    private static final int TEAL_OUT = 0x5EEAD4;
    private static final int TEAL_OUT2 = 0x14B8A6;
    private static final int TEAL_IN = 0xA5F3FC;
    private static final int TEAL_IN2 = 0x2DD4BF;

    public GlowDrawable(float radiusDp, int fillColor, int glowColor, float density, boolean active) {
        this.radius = radiusDp * density;
        this.d = density;
        this.fillColor = fillColor;
        this.glowColor = pickTeal(glowColor);
        this.active = active;
        fillP.setStyle(Paint.Style.FILL);
        glowP.setStyle(Paint.Style.STROKE);
    }

    /** 旧调用方传的蓝色一律映射为青绿，保证全局观感一致。 */
    private static int pickTeal(int c) {
        int base = c & 0x00FFFFFF;
        if (base == 0x3B82F6 || base == 0x60A5FA || base == 0x2563EB) return TEAL_OUT2;
        if (base == 0x14B8A6 || base == 0x2DD4BF || base == 0x5EEAD4) return base;
        return base;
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

        // 外层大面积柔光（用描边 + 阴影晕开，保持无硬边框）
        float inset = d * 1.6f;
        rf.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
        glowP.setStrokeWidth(d * 1.0f);
        glowP.setColor((0x33 << 24) | TEAL_OUT);
        glowP.setShadowLayer(d * 10f, 0f, 0f, (0xFF << 24) | TEAL_OUT2);
        canvas.drawRoundRect(rf, Math.max(1f, radius - inset * 0.5f), Math.max(1f, radius - inset * 0.5f), glowP);

        // 内层紧一点的高亮光晕，增加层次
        float in2 = d * 2.6f;
        rf.set(b.left + in2, b.top + in2, b.right - in2, b.bottom - in2);
        glowP.setStrokeWidth(d * 1.2f);
        glowP.setColor((0x22 << 24) | TEAL_OUT);
        glowP.setShadowLayer(d * 14f, 0f, 0f, (0xAA << 24) | TEAL_IN2);
        canvas.drawRoundRect(rf, Math.max(1f, radius - in2 * 0.5f), Math.max(1f, radius - in2 * 0.5f), glowP);

        // 内侧贴边渐淡（与主页大图标向内扩散一致）
        glowP.setStyle(Paint.Style.STROKE);
        glowP.setStrokeWidth(d * 2.2f);
        glowP.setColor((0x40 << 24) | TEAL_IN);
        glowP.setShadowLayer(d * 5f, 0f, 0f, (0x99 << 24) | TEAL_IN2);
        float r3 = Math.max(1f, radius - in2 * 0.5f);
        canvas.drawRoundRect(rf, r3, r3, glowP);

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