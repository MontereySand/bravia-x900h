package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** White outline following focus, with a small outer halo on Home. */
public class GlassView extends View {
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;
    private float radius;
    private boolean halo;

    public GlassView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        radius = 20f * density;
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(2f * density);
        rim.setColor(0xCCFFFFFF);
        glow.setStyle(Paint.Style.STROKE);
        // The spring moves this layer without redrawing the highlight each frame.
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    void enableHalo() {
        halo = true;
        invalidate();
    }

    void setRadius(float px) {
        radius = px;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float inset = 6f * density;
        rect.set(inset, inset, getWidth() - inset, getHeight() - inset);
        if (halo) {
            int rings = 12;
            float step = inset / rings;
            glow.setStrokeWidth(step + 0.5f);
            for (int i = 0; i < rings; i++) {
                float o = step * (i + 0.5f);
                glow.setColor((24 - i * 2) << 24 | 0xFFFFFF);
                canvas.drawRoundRect(rect.left - o, rect.top - o, rect.right + o, rect.bottom + o,
                        radius + o, radius + o, glow);
            }
        }
        canvas.drawRoundRect(rect, radius, radius, rim);
    }
}
