package com.lessonnotes.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** A scrolling bar meter of the microphone level while recording. */
public class LevelView extends View {
    private final float[] history = new float[36];
    private int head;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            boolean live = LiveTranscribeService.isRunning() && !LiveTranscribeService.isPaused() && !LiveTranscribeService.isFinishing();
            history[head] = live ? LiveTranscribeService.level() : 0f;
            head = (head + 1) % history.length;
            invalidate();
            postDelayed(this, 80);
        }
    };

    public LevelView(Context c) { super(c); }
    public LevelView(Context c, AttributeSet a) { super(c, a); }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(poll);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(poll);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int n = history.length;
        float w = getWidth(), h = getHeight();
        float slot = w / n;
        float bar = slot * 0.5f;
        float min = bar;
        boolean live = LiveTranscribeService.isRunning() && !LiveTranscribeService.isPaused();
        paint.setColor(getContext().getColor(live ? R.color.rec : R.color.line));
        for (int i = 0; i < n; i++) {
            float v = history[(head + i) % n];
            float bh = Math.max(min, v * h);
            float x = i * slot + (slot - bar) / 2;
            float y = (h - bh) / 2;
            canvas.drawRoundRect(x, y, x + bar, y + bh, bar / 2, bar / 2, paint);
        }
    }
}
