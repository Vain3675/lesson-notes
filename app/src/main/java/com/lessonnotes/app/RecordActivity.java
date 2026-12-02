package com.lessonnotes.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Listens to the lesson with the phone's speech recogniser and builds a transcript.
 * The recogniser stops after each pause in speech, so it is restarted in a loop.
 */
public class RecordActivity extends Activity implements RecognitionListener {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final StringBuilder transcript = new StringBuilder();
    private String partial = "";

    private SpeechRecognizer recognizer;
    private boolean recording;
    private boolean muted;
    private long elapsedMs;
    private long startedAt;

    private TextView timerView, statusView, transcriptView;
    private ScrollView scroll;
    private ImageButton mic;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long ms = totalMs();
            long s = ms / 1000;
            timerView.setText(s >= 3600
                    ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                    : String.format(Locale.US, "%02d:%02d", s / 60, s % 60));
            if (recording) handler.postDelayed(this, 500);
        }
    };
    private final Runnable listen = this::startListening;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_record);
        timerView = findViewById(R.id.timer);
        statusView = findViewById(R.id.status);
        transcriptView = findViewById(R.id.transcript);
        scroll = findViewById(R.id.scroll);
        mic = findViewById(R.id.mic);

        if (b != null) {
            transcript.append(b.getString("transcript", ""));
            elapsedMs = b.getLong("elapsed");
            if (transcript.length() > 0) statusView.setText("Paused");
        }
        mic.setOnClickListener(v -> {
            if (recording) pause("Paused");
            else begin();
        });
        findViewById(R.id.finish).setOnClickListener(v -> finishLesson());
        findViewById(R.id.back).setOnClickListener(v -> onBackPressed());
        showTranscript();
        tick.run();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        commitPartial();
        out.putString("transcript", transcript.toString());
        out.putLong("elapsed", totalMs());
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Speech recognition only works while the app is on screen.
        if (recording) pause("Paused because the app left the screen. Tap the microphone to continue.");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        destroyRecognizer();
        setMuted(false);
    }

    @Override
    public void onBackPressed() {
        commitPartial();
        if (transcript.length() == 0) {
            finish();
            return;
        }
        new AlertDialog.Builder(this)
                .setMessage("Discard this recording?")
                .setNegativeButton("Keep", null)
                .setPositiveButton("Discard", (d, w) -> finish())
                .show();
    }

    private long totalMs() {
        return elapsedMs + (recording ? SystemClock.elapsedRealtime() - startedAt : 0);
    }

    // ---- start / pause / finish ----

    private void begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("Speech recognition is not available")
                    .setMessage("This phone has no speech recognition service turned on. Install or enable "
                            + "\"Speech Recognition & Synthesis\" by Google from the Play Store, then try again.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        recording = true;
        startedAt = SystemClock.elapsedRealtime();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        mic.setImageResource(R.drawable.ic_pause);
        statusView.setText("Listening…");
        setMuted(true);
        handler.post(tick);
        startListening();
    }

    private void pause(String status) {
        if (recording) elapsedMs += SystemClock.elapsedRealtime() - startedAt;
        recording = false;
        handler.removeCallbacks(listen);
        destroyRecognizer();
        commitPartial();
        setMuted(false);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        mic.setImageResource(R.drawable.ic_mic);
        statusView.setText(status);
        showTranscript();
        tick.run();
    }

    private void finishLesson() {
        if (recording) pause("Paused");
        commitPartial();
        String text = transcript.toString().trim();
        if (text.isEmpty()) {
            Toast.makeText(this, "Nothing has been recorded yet.", Toast.LENGTH_SHORT).show();
            return;
        }
        Store.Lesson l = Store.create(this, text, (int) (elapsedMs / 1000));
        startActivity(new Intent(this, LessonActivity.class).putExtra("id", l.id).putExtra("generate", true));
        finish();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            begin();
        } else {
            statusView.setText("Microphone permission is needed to record. Allow it in the phone's app settings.");
        }
    }

    // ---- recogniser loop ----

    private void startListening() {
        if (!recording) return;
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(this);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        String lang = Prefs.language(this);
        if (!lang.isEmpty()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        try {
            recognizer.startListening(i);
        } catch (RuntimeException e) {
            restart(1000, true);
        }
    }

    private void restart(long delayMs, boolean fresh) {
        if (!recording) return;
        if (fresh) destroyRecognizer();
        handler.removeCallbacks(listen);
        handler.postDelayed(listen, delayMs);
    }

    private void destroyRecognizer() {
        if (recognizer != null) {
            try {
                recognizer.cancel();
                recognizer.destroy();
            } catch (RuntimeException ignored) {
            }
            recognizer = null;
        }
    }

    /** The recogniser beeps every time it restarts; silence that while recording. */
    private void setMuted(boolean mute) {
        if (mute == muted) return;
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            muted = mute;
        } catch (RuntimeException ignored) {
        }
    }

    private static String first(Bundle b) {
        if (b == null) return "";
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list == null || list.isEmpty() || list.get(0) == null ? "" : list.get(0).trim();
    }

    private void commitPartial() {
        append(partial);
        partial = "";
    }

    private void append(String text) {
        if (text.isEmpty()) return;
        if (transcript.length() > 0) transcript.append(' ');
        transcript.append(text);
    }

    private void showTranscript() {
        SpannableStringBuilder sb = new SpannableStringBuilder(transcript);
        if (!partial.isEmpty()) {
            if (sb.length() > 0) sb.append(' ');
            int st = sb.length();
            sb.append(partial);
            sb.setSpan(new ForegroundColorSpan(getColor(R.color.ink_soft)), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        transcriptView.setText(sb);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    public void onResults(Bundle results) {
        if (!recording) return;
        String text = first(results);
        partial = "";
        append(text);
        showTranscript();
        statusView.setText("Listening…");
        restart(50, false);
    }

    @Override
    public void onPartialResults(Bundle results) {
        if (!recording) return;
        String text = first(results);
        if (!text.isEmpty()) {
            partial = text;
            showTranscript();
        }
    }

    @Override
    public void onError(int error) {
        if (!recording) return;
        // Keep whatever was heard before the error rather than losing it.
        commitPartial();
        showTranscript();
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                statusView.setText("Listening…");
                restart(50, false);
                break;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                pause("Microphone permission is needed to record.");
                break;
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
            case SpeechRecognizer.ERROR_SERVER:
                statusView.setText("Speech recognition lost its connection. Retrying…");
                restart(2000, true);
                break;
            case 12: // ERROR_LANGUAGE_NOT_SUPPORTED
            case 13: // ERROR_LANGUAGE_UNAVAILABLE
                pause("That lesson language is not available on this phone. Change it in Settings.");
                break;
            default:
                restart(500, true);
        }
    }

    @Override public void onReadyForSpeech(Bundle params) {}
    @Override public void onBeginningOfSpeech() {}
    @Override public void onRmsChanged(float rmsdB) {}
    @Override public void onBufferReceived(byte[] buffer) {}
    @Override public void onEndOfSpeech() {}
    @Override public void onEvent(int eventType, Bundle params) {}
}
