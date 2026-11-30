package com.nex6.filmsim;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * Full-screen transparent overlay for the AF reticle.
 * Stays View.VISIBLE permanently so Android 2.3's SurfaceView transparent-region
 * IPC never recalculates on menu/HUD visibility changes.
 */
public class ReticleOverlayView extends View {
    private float cx = 270f;
    private float cy = 240f;
    private int color = 0x99F3E9D2;
    private boolean shown = true;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public ReticleOverlayView(Context context) {
        super(context);
        init();
    }

    public ReticleOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public ReticleOverlayView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init();
    }

    private void init() {
        paint.setTextSize(26f);
        paint.setTextAlign(Paint.Align.CENTER);
    }

    public void setCenter(int x, int y) {
        if (Math.round(cx) == x && Math.round(cy) == y) return;
        invalidateReticleBox();
        cx = x;
        cy = y;
        invalidateReticleBox();
    }

    public void setReticleColor(int c) {
        if (color == c) return;
        color = c;
        if (shown) invalidateReticleBox();
    }

    public void setReticleShown(boolean s) {
        if (shown == s) return;
        shown = s;
        invalidateReticleBox();
    }

    private void invalidateReticleBox() {
        int l = Math.max(0, (int) cx - 44);
        int t = Math.max(0, (int) cy - 24);
        int r = (int) cx + 44;
        int b = (int) cy + 24;
        invalidate(l, t, r, b);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!shown) return;
        paint.setColor(color);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText("[ + ]", cx, baseline, paint);
    }
}
