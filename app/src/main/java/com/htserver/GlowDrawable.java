package com.htserver;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * v66: 沙发桌面风格「发光阴影」背景。
 * 焦点/按下时沿圆角向内叠多层渐隐光晕 + 高斯阴影，不画硬边框；普通态只画圆角填充。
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

        // 先画填充
        if (fillColor != 0) {
            fillP.setColor(fillColor);
            rf.set(b.left, b.top, b.right, b.bottom);
            canvas.drawRoundRect(rf, radius, radius, fillP);
        }

        if (!active) return;

        int base = glowColor & 0x00FFFFFF;
        // 由外向内叠多层渐隐描边，形成外发光（形状随圆角）
        int layers = 6;
        float maxInset = d * layers * 1.3f;
        for (int k = layers; k >= 1; k--) {
            float grow = d * k * 1.3f;
            rf.set(b.left + grow * 0.35f, b.top + grow * 0.35f,
                    b.right - grow * 0.35f, b.bottom - grow * 0.35f);
            glowP.setStrokeWidth(d * (1.8f + k * 1.2f));
            int a = (int) (135f * (1f - (k - 1) / (float) layers));
            glowP.setColor((Math.max(12, a) << 24) | base);
            canvas.drawRoundRect(rf, Math.max(1f, radius - grow * 0.2f), Math.max(1f, radius - grow * 0.2f), glowP);
        }
        // 最内圈：带高斯阴影的柔光（不描硬边）
        float in = d * 1.2f;
        rf.set(b.left + in, b.top + in, b.right - in, b.bottom - in);
        glowP.setStrokeWidth(d * 2.4f);
        glowP.setColor((0x00AA << 24) | base);
        glowP.setShadowLayer(d * 6f, 0f, 0f, glowColor);
        canvas.drawRoundRect(rf, Math.max(1f, radius - in * 0.4f), Math.max(1f, radius - in * 0.4f), glowP);
        glowP.clearShadowLayer();
        // 顶部一层淡高光，模拟沙发桌面那种发亮边
        float hl = d * 1.0f;
        rf.set(b.left + hl, b.top + hl, b.right - hl, b.bottom - hl);
        glowP.setStrokeWidth(d * 1.2f);
        glowP.setColor(0x55FFFFFF);
        canvas.drawRoundRect(rf, Math.max(1f, radius - hl * 0.4f), Math.max(1f, radius - hl * 0.4f), glowP);
        if (maxInset < 0) return;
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
