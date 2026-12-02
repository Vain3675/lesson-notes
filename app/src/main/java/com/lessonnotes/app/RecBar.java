package com.lessonnotes.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import java.util.Locale;

/** The red "Recording" bar shown at the top of every screen while a lesson is being recorded. */
final class RecBar {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TextView bar;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            update();
            if (LiveTranscribeService.isRunning()) handler.postDelayed(this, 1000);
        }
    };

    RecBar(Activity a) {
        bar = a.findViewById(R.id.recBar);
        if (bar != null) {
            bar.setOnClickListener(v -> a.startActivity(new Intent(a, RecordActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)));
        }
    }

    void resume() {
        handler.removeCallbacks(tick);
        tick.run();
    }

    void pause() { handler.removeCallbacks(tick); }

    private void update() {
        if (bar == null) return;
        if (!LiveTranscribeService.isRunning()) {
            bar.setVisibility(View.GONE);
            return;
        }
        bar.setVisibility(View.VISIBLE);
        if (LiveTranscribeService.isFinishing()) {
            bar.setText("Saving your recording…   ·   tap to see");
            return;
        }
        bar.setText((LiveTranscribeService.isPaused() ? "❚❚  Paused  " : "●  Recording  ")
                + clock(LiveTranscribeService.elapsedMs()) + "   ·   tap to return");
    }

    static String clock(long ms) {
        long s = ms / 1000;
        return s >= 3600
                ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                : String.format(Locale.US, "%02d:%02d", s / 60, s % 60);
    }
}
