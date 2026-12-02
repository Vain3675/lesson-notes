package com.lessonnotes.app;

import android.Manifest;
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
import android.widget.Button;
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
    private TextView timerView, statusView, hintsView, transcriptView, subjectView, mainLabel, discardView;
    private ScrollView scroll;
    private ImageButton mainButton;
    private Button pauseButton;
    private View controls;
    private String subject;
    private long startRequestedAt;
    private int shownLength = -1;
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
        statusView = findViewById(R.id.status);
        hintsView = findViewById(R.id.hints);
        transcriptView = findViewById(R.id.transcript);
        subjectView = findViewById(R.id.subject);
        mainLabel = findViewById(R.id.mainLabel);
        discardView = findViewById(R.id.discard);
        scroll = findViewById(R.id.scroll);
        mainButton = findViewById(R.id.main);
        pauseButton = findViewById(R.id.pause);
        controls = findViewById(R.id.controls);

        subject = LiveTranscribeService.isRunning() ? LiveTranscribeService.subject() : Prefs.lastSubject(this);

        mainButton.setOnClickListener(v -> {
            if (LiveTranscribeService.isRunning()) confirmStop();
            else begin();
        });
        pauseButton.setOnClickListener(v -> LiveTranscribeService.togglePause());
        findViewById(R.id.mark).setOnClickListener(v -> LiveTranscribeService.markImportant());
        findViewById(R.id.catchUp).setOnClickListener(v -> catchUp());
        subjectView.setOnClickListener(v -> chooseSubject());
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
        boolean running = LiveTranscribeService.isRunning();
        boolean paused = LiveTranscribeService.isPaused();
        if (running) startRequestedAt = 0;

        subjectView.setText("Subject: " + (subject.isEmpty() ? "None" : subject) + "  ▾");
        controls.setVisibility(running ? View.VISIBLE : View.GONE);
        discardView.setVisibility(running ? View.VISIBLE : View.GONE);
        mainButton.setImageResource(running ? R.drawable.ic_stop : R.drawable.ic_mic);
        mainLabel.setText(running ? "Tap to stop and make notes" : "Tap to start recording");
        pauseButton.setText(paused ? "Resume" : "Pause");

        if (running) statusView.setText(LiveTranscribeService.status());
        else if (startRequestedAt != 0) statusView.setText("Starting…");
        else if (LiveTranscribeService.startError != null) statusView.setText(LiveTranscribeService.startError);
        else statusView.setText("Keeps recording with the screen off or in other apps");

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
                        begin();
                    })
                    .show();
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
        if (Draft.recover(this) != null) Toast.makeText(this, "An interrupted recording was saved to your lessons.", Toast.LENGTH_LONG).show();
        Prefs.setLastSubject(this, subject);
        shownLength = -1;
        transcriptView.setText("");
        LiveTranscribeService.start(this, subject);
        startRequestedAt = SystemClock.elapsedRealtime();
        refresh();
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
                    String id = LiveTranscribeService.finish(this);
                    if (id == null) {
                        Toast.makeText(this, "Nothing was transcribed, so there is nothing to make notes from.", Toast.LENGTH_LONG).show();
                        refresh();
                        return;
                    }
                    startActivity(new Intent(this, LessonActivity.class).putExtra("id", id).putExtra("generate", true));
                    finish();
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
                    if (which == items.size() - 1) {
                        newSubject();
                    } else {
                        setSubject(which == 0 ? "" : items.get(which));
                    }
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
        String all = (LiveTranscribeService.text() + " " + LiveTranscribeService.partialText()).trim();
        String[] words = all.isEmpty() ? new String[0] : all.split("\\s+");
        if (words.length < 30) {
            Toast.makeText(this, "Not enough has been said yet to catch you up.", Toast.LENGTH_SHORT).show();
            return;
        }
        StringBuilder recent = new StringBuilder();
        for (int i = Math.max(0, words.length - 900); i < words.length; i++) recent.append(words[i]).append(' ');

        TextView body = new TextView(this);
        body.setTextSize(16);
        body.setTextColor(getColor(R.color.ink));
        body.setLineSpacing(0, 1.2f);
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
