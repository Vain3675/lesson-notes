package com.lessonnotes.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

public class LessonActivity extends Activity {
    private String id;
    private Store.Lesson lesson;
    private boolean showTranscript;

    private TextView title, meta, notes, tabNotes, tabTranscript, busyText;
    private EditText transcript;
    private View notesScroll, busy, spinner;
    private Button retry;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_lesson);
        id = getIntent().getStringExtra("id");
        lesson = Store.load(this, id);
        if (lesson == null) {
            finish();
            return;
        }
        title = findViewById(R.id.title);
        meta = findViewById(R.id.meta);
        notes = findViewById(R.id.notes);
        tabNotes = findViewById(R.id.tabNotes);
        tabTranscript = findViewById(R.id.tabTranscript);
        transcript = findViewById(R.id.transcript);
        notesScroll = findViewById(R.id.notesScroll);
        busy = findViewById(R.id.busy);
        spinner = findViewById(R.id.spinner);
        busyText = findViewById(R.id.busyText);
        retry = findViewById(R.id.retry);

        transcript.setText(lesson.transcript);
        if (b != null) showTranscript = b.getBoolean("showTranscript");

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.share).setOnClickListener(v -> share());
        findViewById(R.id.redo).setOnClickListener(v -> chooseStyle());
        findViewById(R.id.delete).setOnClickListener(v -> confirmDelete());
        title.setOnClickListener(v -> rename());
        tabNotes.setOnClickListener(v -> { showTranscript = false; render(); });
        tabTranscript.setOnClickListener(v -> { showTranscript = true; render(); });
        retry.setOnClickListener(v -> {
            if (Prefs.ready(this)) generate(Prefs.style(this));
            else startActivity(new Intent(this, SettingsActivity.class));
        });

        if (b == null && getIntent().getBooleanExtra("generate", false)) NotesJob.start(this, id, Prefs.style(this));
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("showTranscript", showTranscript);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (lesson == null) return;
        NotesJob.setListener(this::reload);
        reload();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (lesson == null) return;
        NotesJob.setListener(null);
        saveTranscript();
    }

    /** Writes transcript edits to disk, on top of the latest saved copy so finished notes are not overwritten. */
    private void saveTranscript() {
        if (NotesJob.isRunning(id)) return; // the job is updating this lesson
        String edited = transcript.getText().toString();
        Store.Lesson latest = Store.load(this, id);
        if (latest == null || edited.equals(latest.transcript)) return;
        latest.transcript = edited;
        Store.save(this, latest);
        lesson = latest;
    }

    private void reload() {
        Store.Lesson latest = Store.load(this, id);
        if (latest == null) {
            finish();
            return;
        }
        // Show a transcript that arrived from the server, unless the person has typed over it.
        String shown = transcript.getText().toString();
        if (shown.equals(lesson.transcript) && !latest.transcript.equals(shown)) transcript.setText(latest.transcript);
        lesson = latest;
        render();
    }

    private void render() {
        title.setText(lesson.title);
        meta.setText(lesson.meta());
        tabNotes.setTextColor(getColor(showTranscript ? R.color.ink_soft : R.color.accent));
        tabTranscript.setTextColor(getColor(showTranscript ? R.color.accent : R.color.ink_soft));

        boolean running = NotesJob.isRunning(id);
        String error = NotesJob.error(id);
        boolean overlay = !showTranscript && (running || error != null || lesson.notes.isEmpty());

        transcript.setVisibility(showTranscript ? View.VISIBLE : View.GONE);
        notesScroll.setVisibility(!showTranscript && !overlay ? View.VISIBLE : View.GONE);
        busy.setVisibility(overlay ? View.VISIBLE : View.GONE);

        if (overlay) {
            spinner.setVisibility(running ? View.VISIBLE : View.GONE);
            retry.setVisibility(running ? View.GONE : View.VISIBLE);
            if (running) {
                busyText.setText(NotesJob.stage(id));
            } else if (error != null) {
                busyText.setText(error);
                retry.setText(Prefs.ready(this) ? "Try again" : "Open Settings");
            } else {
                busyText.setText("No notes yet for this lesson.");
                retry.setText(Prefs.ready(this) ? "Make notes" : "Open Settings");
            }
        } else if (!showTranscript) {
            notes.setText(Markdown.render(lesson.notes, getResources().getDisplayMetrics().density));
        }
    }

    private void generate(int style) {
        saveTranscript();
        NotesJob.start(this, id, style);
        showTranscript = false;
        render();
    }

    private void chooseStyle() {
        if (NotesJob.isRunning(id)) return;
        new AlertDialog.Builder(this)
                .setTitle("Rewrite the notes as")
                .setItems(Prefs.STYLES, (d, which) -> generate(which))
                .show();
    }

    private void share() {
        boolean useNotes = !lesson.notes.isEmpty() && !showTranscript;
        String body = useNotes ? lesson.notes : transcript.getText().toString();
        if (body.trim().isEmpty()) return;
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, lesson.title)
                .putExtra(Intent.EXTRA_TEXT, lesson.title + "\n\n" + body);
        startActivity(Intent.createChooser(send, useNotes ? "Share notes" : "Share transcript"));
    }

    private void rename() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setText(lesson.title);
        input.setSelectAllOnFocus(true);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this)
                .setTitle("Lesson title")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String t = input.getText().toString().trim();
                    Store.Lesson latest = Store.load(this, id);
                    if (t.isEmpty() || latest == null) return;
                    latest.title = t;
                    Store.save(this, latest);
                    reload();
                })
                .show();
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this)
                .setMessage("Delete this lesson, its transcript and its notes?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    Store.delete(this, id);
                    lesson = null;
                    finish();
                })
                .show();
    }
}
