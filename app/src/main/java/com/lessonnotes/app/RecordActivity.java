package com.lessonnotes.app;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.SpeechRecognizer;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** The recording screen: a window onto LiveTranscribeService, which keeps recording when this screen is closed. */
public class RecordActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView timerView, stateView, statusView, hintsView, transcriptView, subjectView, mainLabel, pauseLabel, catchUpView, saveNow;
    private View stateDot, discardView, controlsLeft, controlsRight;
    private ScrollView scroll;
    private ImageButton mainButton, pauseButton;
    private String subject;
    private long startRequestedAt;
    private boolean stopRequested;
    private boolean lowStorageAccepted;
    private int shownLength = -1;
    private ObjectAnimator blink;
    private final Runnable onChange = this::refresh;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            timerView.setText(RecBar.clock(LiveTranscribeService.elapsedMs()));
            if (startRequestedAt != 0 && !LiveTranscribeService.isRunning()
                    && SystemClock.elapsedRealtime() - startRequestedAt > 5000) {
                startRequestedAt = 0;
                refresh();
            }
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_record);
        timerView = findViewById(R.id.timer);
        stateView = findViewById(R.id.state);
        stateDot = findViewById(R.id.stateDot);
        statusView = findViewById(R.id.status);
        saveNow = findViewById(R.id.saveNow);
        hintsView = findViewById(R.id.hints);
        transcriptView = findViewById(R.id.transcript);
        subjectView = findViewById(R.id.subject);
        mainLabel = findViewById(R.id.mainLabel);
        pauseLabel = findViewById(R.id.pauseLabel);
        catchUpView = findViewById(R.id.catchUp);
        discardView = findViewById(R.id.discard);
        controlsLeft = findViewById(R.id.controlsLeft);
        controlsRight = findViewById(R.id.controlsRight);
        scroll = findViewById(R.id.scroll);
        mainButton = findViewById(R.id.main);
        pauseButton = findViewById(R.id.pause);

        subject = LiveTranscribeService.isRunning() ? LiveTranscribeService.subject() : Prefs.lastSubject(this);
        stopRequested = LiveTranscribeService.isFinishing();
        if (!stopRequested) LiveTranscribeService.consumeFinished();

        blink = ObjectAnimator.ofFloat(stateDot, "alpha", 1f, 0.2f);
        blink.setDuration(700);
        blink.setRepeatMode(ValueAnimator.REVERSE);
        blink.setRepeatCount(ValueAnimator.INFINITE);

        mainButton.setOnClickListener(v -> {
            if (LiveTranscribeService.isFinishing()) return;
            if (LiveTranscribeService.isRunning()) confirmStop();
            else begin();
        });
        pauseButton.setOnClickListener(v -> LiveTranscribeService.togglePause());
        findViewById(R.id.mark).setOnClickListener(v -> LiveTranscribeService.markImportant());
        catchUpView.setOnClickListener(v -> catchUp());
        subjectView.setOnClickListener(v -> chooseSubject());
        saveNow.setOnClickListener(v -> LiveTranscribeService.finishLater());
        findViewById(R.id.back).setOnClickListener(v -> openLessons());
        discardView.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Discard this recording? Its transcript will be deleted.")
                .setNegativeButton("Keep recording", null)
                .setPositiveButton("Discard", (d, w) -> LiveTranscribeService.discard(this))
                .show());
    }

    @Override
    protected void onResume() {
        super.onResume();
        LiveTranscribeService.setListener(onChange);
        shownLength = -1;
        refresh();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        LiveTranscribeService.clearListener(onChange);
        handler.removeCallbacks(tick);
        blink.cancel();
    }

    @Override
    public void onBackPressed() {
        openLessons();
    }

    /** Leaves this screen without touching the recording. */
    private void openLessons() {
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    private void refresh() {
        if (stopRequested && !LiveTranscribeService.isRunning()) {
            String id = LiveTranscribeService.consumeFinished();
            if (id != null) {
                stopRequested = false;
                if (id.isEmpty()) {
                    Toast.makeText(this, "Nothing was transcribed, so there is nothing to make notes from.", Toast.LENGTH_LONG).show();
                } else {
                    startActivity(new Intent(this, LessonActivity.class).putExtra("id", id));
                    finish();
                    return;
                }
            }
        }

        boolean running = LiveTranscribeService.isRunning();
        boolean paused = LiveTranscribeService.isPaused();
        boolean finishing = LiveTranscribeService.isFinishing();
        boolean live = running && !paused && !finishing;
        if (running) startRequestedAt = 0;

        subjectView.setText((subject.isEmpty() ? "No subject" : subject) + "  ▾");
        int controls = running && !finishing ? View.VISIBLE : View.INVISIBLE;
        controlsLeft.setVisibility(controls);
        controlsRight.setVisibility(controls);
        catchUpView.setVisibility(controls);
        discardView.setVisibility(controls);
        mainButton.setImageResource(running ? R.drawable.ic_stop : R.drawable.ic_mic);
        mainButton.setAlpha(finishing ? 0.4f : 1f);
        mainLabel.setText(finishing ? "Saving…" : running ? "Stop" : "Start");
        pauseButton.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
        pauseLabel.setText(paused ? "Resume" : "Pause");
        saveNow.setVisibility(finishing && LiveTranscribeService.pendingParts() > 0 ? View.VISIBLE : View.GONE);

        stateDot.setVisibility(live ? View.VISIBLE : View.GONE);
        if (live && !blink.isRunning()) blink.start();
        if (!live) blink.cancel();
        stateView.setText(finishing ? "Saving" : paused ? "Paused" : running ? "Recording" : "Ready to record");
        stateView.setTextColor(getColor(live ? R.color.rec_dark : R.color.ink_soft));

        if (running) {
            String s = LiveTranscribeService.status();
            int parts = LiveTranscribeService.pendingParts();
            if (LiveTranscribeService.usesChunks() && !finishing && !paused && !LiveTranscribeService.stalled()
                    && !LiveTranscribeService.silenced() && parts > 1) {
                int eta = LiveTranscribeService.etaSeconds();
                s = (LiveTranscribeService.onPhoneWhisper() ? "Your phone is catching up" : "Transcribing")
                        + (eta > 0 ? ": about " + (eta < 60 ? eta + " seconds" : (eta + 59) / 60 + " min") + " behind" : "…");
            }
            statusView.setText(s);
        } else if (startRequestedAt != 0) {
            statusView.setText("Starting…");
        } else if (LiveTranscribeService.startError != null) {
            statusView.setText(LiveTranscribeService.startError);
        } else {
            String engine = Prefs.engine(this);
            statusView.setText(Prefs.ENGINE_LOCAL.equals(engine) ? "Transcribed by Whisper on your phone. Keeps recording with the screen off."
                    : Prefs.ENGINE_GROQ.equals(engine) ? "Transcribed by Whisper via Groq. Keeps recording with the screen off."
                    : "Using the phone's built-in recognition. On-phone Whisper in Settings is far more accurate.");
        }

        if (!running) {
            hintsView.setText("");
            timerView.setText(RecBar.clock(0));
            return;
        }

        String committed = LiveTranscribeService.text();
        String partial = LiveTranscribeService.partialText();
        int marks = Highlights.markCount(committed);
        int cues = Highlights.cueCount(committed);
        List<String> parts = new ArrayList<>();
        if (marks > 0) parts.add("★ " + marks + " marked");
        if (cues > 0) parts.add(cues + (cues == 1 ? " test hint heard" : " test hints heard"));
        hintsView.setText(String.join("   ·   ", parts));

        int length = committed.length() + partial.length();
        if (length == shownLength) return;
        shownLength = length;
        View content = scroll.getChildAt(0);
        boolean atBottom = content == null || content.getBottom() - (scroll.getHeight() + scroll.getScrollY()) < Ui.dp(this, 80);
        SpannableStringBuilder sb = new SpannableStringBuilder(committed);
        Highlights.apply(this, sb);
        if (!partial.isEmpty()) {
            if (sb.length() > 0) sb.append(' ');
            int st = sb.length();
            sb.append(partial);
            sb.setSpan(new ForegroundColorSpan(getColor(R.color.ink_soft)), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        transcriptView.setText(sb);
        if (atBottom) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---- start and stop ----

    private void begin() {
        begin(null);
    }

    /** Starts recording. engineOverride picks a transcription engine for this lesson only. */
    private void begin(String engineOverride) {
        List<String> needed = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33 && !Prefs.askedNotifications(this)
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), 1);
            return;
        }
        if (!Prefs.consentShown(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("Before you record")
                    .setMessage("Only record people who know they are being recorded and agree to it. "
                            + "Some schools and places require permission from the teacher or everyone present.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("I understand", (d, w) -> {
                        Prefs.setConsentShown(this);
                        begin(engineOverride);
                    })
                    .show();
            return;
        }
        String engine = engineOverride != null ? engineOverride : Prefs.engine(this);
        if (Prefs.ENGINE_LOCAL.equals(engine)) {
            if (!WhisperLocal.supported()) {
                new AlertDialog.Builder(this)
                        .setTitle("On-phone Whisper isn't supported here")
                        .setMessage("This phone's processor is too old for on-phone Whisper. You can use the phone's built-in recognition, "
                                + "or add a free Groq key in Settings for Whisper in the cloud.")
                        .setNegativeButton("Open Settings", (d, w) -> startActivity(new Intent(this, SettingsActivity.class)))
                        .setPositiveButton("Use built-in", (d, w) -> begin(Prefs.ENGINE_PHONE))
                        .show();
                return;
            }
            if (!WhisperLocal.modelReady(this)) {
                offerModelDownload();
                return;
            }
        }
        if (Prefs.ENGINE_GROQ.equals(engine) && !Prefs.hasGroqKey(this)) engine = Prefs.ENGINE_PHONE;
        if (Prefs.ENGINE_PHONE.equals(engine) && !SpeechRecognizer.isRecognitionAvailable(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("Speech recognition is not available")
                    .setMessage("This phone has no built-in speech recognition. Choose on-phone Whisper in Settings instead.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        if (!Prefs.ENGINE_PHONE.equals(engine) && !lowStorageAccepted) {
            long free = Device.freeStorageMb(this);
            if (free < 150) {
                String chosen = engine;
                new AlertDialog.Builder(this)
                        .setTitle("Low storage")
                        .setMessage("Your phone has only " + free + " MB free. Audio is saved while it's transcribed, and recording "
                                + "pauses itself if storage runs out. Free some space if you can.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Record anyway", (d, w) -> {
                            lowStorageAccepted = true;
                            begin(chosen);
                        })
                        .show();
                return;
            }
        }
        if (Draft.recover(this) != null) Toast.makeText(this, "A recording that was interrupted has been saved to your lessons.", Toast.LENGTH_LONG).show();
        Prefs.setLastSubject(this, subject);
        shownLength = -1;
        transcriptView.setText("");
        LiveTranscribeService.start(this, subject, engine);
        startRequestedAt = SystemClock.elapsedRealtime();
        refresh();
    }

    /** The speech model is a one-time download; offer it before the first on-phone recording. */
    private void offerModelDownload() {
        new AlertDialog.Builder(this)
                .setTitle("Download the speech model")
                .setMessage("On-phone Whisper needs a one-time " + WhisperLocal.sizeMb(this) + " MB download. Wi-Fi is best. "
                        + "After that, transcription is free and works offline.")
                .setNegativeButton("Use built-in this time", (d, w) -> begin(Prefs.ENGINE_PHONE))
                .setPositiveButton("Download", (d, w) -> downloadModel())
                .show();
    }

    private void downloadModel() {
        android.widget.ProgressBar bar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        TextView label = new TextView(this);
        label.setTextColor(getColor(R.color.ink_soft));
        label.setText("Starting…");
        label.setPadding(0, Ui.dp(this, 8), 0, 0);
        boolean[] cancelled = {false};
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Downloading the speech model")
                .setView(Ui.form(this, bar, label))
                .setCancelable(false)
                .setNegativeButton("Cancel", (d, w) -> cancelled[0] = true)
                .show();
        Bg.run(() -> {
            try {
                WhisperLocal.download(this, new WhisperLocal.Progress() {
                    @Override public void update(long done, long total) {
                        Bg.ui(() -> {
                            if (total > 0) bar.setProgress((int) (done * 1000 / total));
                            label.setText((done / (1024 * 1024)) + " of " + (total > 0 ? total / (1024 * 1024) : "?") + " MB");
                        });
                    }
                    @Override public boolean cancelled() { return cancelled[0] || isDestroyed(); }
                });
                Bg.ui(() -> {
                    dialog.dismiss();
                    if (!isDestroyed()) begin();
                });
            } catch (Exception e) {
                Bg.ui(() -> {
                    dialog.dismiss();
                    if (!cancelled[0] && !isDestroyed()) {
                        new AlertDialog.Builder(this).setMessage(Ui.errorText(e)).setPositiveButton("OK", null).show();
                    }
                });
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        for (String p : permissions) {
            if (Manifest.permission.POST_NOTIFICATIONS.equals(p)) Prefs.setAskedNotifications(this);
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            begin();
        } else {
            statusView.setText("Microphone permission is needed to record. Allow it in the phone's app settings.");
        }
    }

    private void confirmStop() {
        new AlertDialog.Builder(this)
                .setMessage("Stop recording and make notes?")
                .setNegativeButton("Keep recording", null)
                .setPositiveButton("Stop", (d, w) -> {
                    stopRequested = true;
                    LiveTranscribeService.finish();
                    refresh();
                })
                .show();
    }

    // ---- subject ----

    private void chooseSubject() {
        List<String> subjects = Prefs.subjects(this);
        List<String> items = new ArrayList<>();
        items.add("No subject");
        items.addAll(subjects);
        items.add("New subject…");
        new AlertDialog.Builder(this)
                .setTitle("Subject")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == items.size() - 1) newSubject();
                    else setSubject(which == 0 ? "" : items.get(which));
                })
                .show();
    }

    private void newSubject() {
        EditText name = Ui.field(this, "Subject name, e.g. Biology", false);
        new AlertDialog.Builder(this)
                .setTitle("New subject")
                .setView(Ui.form(this, name))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Add", (d, w) -> {
                    String s = name.getText().toString().trim();
                    if (s.isEmpty()) return;
                    Prefs.addSubject(this, s);
                    setSubject(s);
                })
                .show();
    }

    private void setSubject(String s) {
        subject = s;
        Prefs.setLastSubject(this, s);
        LiveTranscribeService.setSubject(s);
        refresh();
    }

    // ---- catch me up ----

    private void catchUp() {
        if (!Ui.requireKey(this)) return;
        String all = Chunks.stripTimestamps(LiveTranscribeService.text() + " " + LiveTranscribeService.partialText())
                .replace(LiveTranscribeService.MARK, "").trim();
        String[] words = all.isEmpty() ? new String[0] : all.split("\\s+");
        if (words.length < 30) {
            Toast.makeText(this, LiveTranscribeService.usesChunks()
                    ? "Not enough has been transcribed yet. Try again in half a minute."
                    : "Not enough has been said yet to catch you up.", Toast.LENGTH_SHORT).show();
            return;
        }
        StringBuilder recent = new StringBuilder();
        for (int i = Math.max(0, words.length - 900); i < words.length; i++) recent.append(words[i]).append(' ');

        TextView body = new TextView(this);
        body.setTextSize(16);
        body.setTextColor(getColor(R.color.ink));
        body.setLineSpacing(Ui.dp(this, 4), 1f);
        body.setPadding(Ui.dp(this, 24), Ui.dp(this, 8), Ui.dp(this, 24), 0);
        body.setText("Reading the last few minutes…");
        ScrollView sv = new ScrollView(this);
        sv.addView(body);
        new AlertDialog.Builder(this)
                .setTitle("While you were away")
                .setView(sv)
                .setPositiveButton("Back to class", null)
                .show();

        String key = Prefs.apiKey(this);
        String model = Prefs.model(this);
        String transcript = recent.toString().trim();
        Bg.run(() -> {
            try {
                ClaudeClient.Result r = ClaudeClient.send(key, model, ClaudeClient.request(model, 1200, Prompts.catchUp(),
                        ClaudeClient.userMessage("<recent_transcript>\n" + transcript + "\n</recent_transcript>")), null);
                Bg.ui(() -> {
                    LiveTranscribeService.addCost(r.cost);
                    body.setText(Markdown.render(this, r.text));
                });
            } catch (Exception e) {
                Bg.ui(() -> body.setText(Ui.errorText(e)));
            }
        });
    }
}
