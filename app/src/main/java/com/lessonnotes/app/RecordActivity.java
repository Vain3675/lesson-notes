package com.lessonnotes.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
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

import java.io.File;
import java.util.ArrayList;
import java.util.Locale;

/**
 * The recording screen. It works in one of two ways:
 *
 * Cloud mode: RecordService records audio in the background and the server transcribes it afterwards.
 * Own-key mode: the phone's speech recogniser builds the transcript live. The recogniser stops after
 * each pause in speech, so it is restarted in a loop, and it only runs while this screen is visible.
 */
public class RecordActivity extends Activity implements RecognitionListener {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean cloud;

    // Cloud mode
    private long startRequestedAt;

    // Own-key mode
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
            handler.removeCallbacks(this);
            if (cloud) syncWithService();
            long s = totalMs() / 1000;
            timerView.setText(s >= 3600
                    ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                    : String.format(Locale.US, "%02d:%02d", s / 60, s % 60));
            if (cloud || recording) handler.postDelayed(this, 500);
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

        cloud = RecordService.isActive() || Prefs.cloud(this);
        if (cloud) {
            transcriptView.setHint("Audio is recorded while the timer runs. You can lock the screen or switch apps.\n\n"
                    + "When you finish, the recording is transcribed and turned into notes.");
        } else if (b != null) {
            transcript.append(b.getString("transcript", ""));
            elapsedMs = b.getLong("elapsed");
            if (transcript.length() > 0) statusView.setText("Paused");
        }
        mic.setOnClickListener(v -> {
            if (cloud) {
                if (RecordService.isActive()) RecordService.setPaused(!RecordService.isPaused());
                else begin();
                tick.run();
            } else if (recording) {
                pause("Paused");
            } else {
                begin();
            }
        });
        findViewById(R.id.finish).setOnClickListener(v -> finishLesson());
        findViewById(R.id.back).setOnClickListener(v -> onBackPressed());
        if (!cloud) showTranscript();
    }

    @Override
    protected void onStart() {
        super.onStart();
        tick.run();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (cloud) return;
        commitPartial();
        out.putString("transcript", transcript.toString());
        out.putLong("elapsed", totalMs());
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(tick);
        // Live speech recognition only works while the app is on screen. Audio recording carries on.
        if (!cloud && recording) pause("Paused because the app left the screen. Tap the microphone to continue.");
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
        if (cloud) {
            if (!RecordService.isActive()) {
                finish();
                return;
            }
            new AlertDialog.Builder(this)
                    .setMessage("Recording continues in the background if you leave this screen.")
                    .setPositiveButton("Leave", (d, w) -> finish())
                    .setNegativeButton("Discard recording", (d, w) -> {
                        RecordService.discard();
                        finish();
                    })
                    .setNeutralButton("Stay", null)
                    .show();
            return;
        }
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
        if (cloud) return RecordService.elapsedMs();
        return elapsedMs + (recording ? SystemClock.elapsedRealtime() - startedAt : 0);
    }

    // ---- start / pause / finish ----

    private void begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // The notification permission lets Android show the "Recording lesson" notice; recording works without it.
            requestPermissions(cloud && Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        if (!Prefs.consentShown(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("Before you record")
                    .setMessage("Only record people who know they are being recorded and agree to it. "
                            + "Some schools and places require permission from the teacher or everyone present."
                            + (cloud ? "\n\nRecordings are sent to the Lesson Notes server to be transcribed and are deleted from this phone afterwards." : ""))
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("I understand", (d, w) -> {
                        Prefs.setConsentShown(this);
                        begin();
                    })
                    .show();
            return;
        }
        if (cloud) {
            startRequestedAt = SystemClock.elapsedRealtime();
            RecordService.start(this);
            statusView.setText("Starting…");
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
        tick.run();
        startListening();
    }

    /** Cloud mode: make the button and status line match what the service is doing. */
    private void syncWithService() {
        if (RecordService.isActive()) {
            startRequestedAt = 0;
            boolean paused = RecordService.isPaused();
            mic.setImageResource(paused ? R.drawable.ic_mic : R.drawable.ic_pause);
            statusView.setText(paused ? "Paused" : "Recording…");
        } else if (startRequestedAt != 0) {
            if (SystemClock.elapsedRealtime() - startRequestedAt > 4000) {
                startRequestedAt = 0;
                statusView.setText("Recording could not start. Another app may be using the microphone.");
            }
        } else {
            mic.setImageResource(R.drawable.ic_mic);
            if (statusView.getText().toString().equals("Recording…") || statusView.getText().toString().equals("Paused")) {
                statusView.setText("Tap the microphone to start");
            }
        }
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
        Store.Lesson l;
        if (cloud) {
            if (!RecordService.isActive()) {
                Toast.makeText(this, "Nothing has been recorded yet.", Toast.LENGTH_SHORT).show();
                return;
            }
            File audio = RecordService.finish();
            if (audio == null) {
                Toast.makeText(this, "The recording was too short to save.", Toast.LENGTH_SHORT).show();
                tick.run();
                return;
            }
            l = Store.create(this, "", audio.getAbsolutePath(), RecordService.lastDurationSec);
        } else {
            if (recording) pause("Paused");
            commitPartial();
            String text = transcript.toString().trim();
            if (text.isEmpty()) {
                Toast.makeText(this, "Nothing has been recorded yet.", Toast.LENGTH_SHORT).show();
                return;
            }
            l = Store.create(this, text, (int) (elapsedMs / 1000));
        }
        startActivity(new Intent(this, LessonActivity.class).putExtra("id", l.id).putExtra("generate", true));
        finish();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            begin();
        } else {
            statusView.setText("Microphone permission is needed to record. Allow it in the phone's app settings.");
        }
    }

    // ---- own-key mode: recogniser loop ----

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
