package com.lessonnotes.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class LessonActivity extends Activity {
    private String id;
    private Store.Lesson lesson;
    private boolean showTranscript;
    private RecBar recBar;
    private String renderedNotes;
    private final Runnable onNotes = this::reload;
    private TextView pendingBanner;
    private android.widget.ImageButton fav;

    private TextView title, meta, notes, tabNotes, tabTranscript, busyText;
    private EditText transcript;
    private ScrollView notesScroll;
    private View busy, spinner;
    private Button retry;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_lesson);
        id = getIntent().getStringExtra("id");
        lesson = id == null ? null : Store.load(this, id);
        if (lesson == null) {
            finish();
            return;
        }
        recBar = new RecBar(this);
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
        pendingBanner = findViewById(R.id.pendingBanner);
        fav = findViewById(R.id.fav);
        fav.setOnClickListener(v -> {
            Store.update(this, id, l -> l.favorite = !l.favorite);
            reload();
        });
        pendingBanner.setOnClickListener(v -> {
            if (PendingJob.isRunning(id)) return;
            saveTranscript();
            PendingJob.start(this, id);
        });

        transcript.setText(Highlights.highlight(this, lesson.transcript));
        tabTranscript.setText(lesson.isMulti() ? "Sources" : "Transcript");
        if (b != null) showTranscript = b.getBoolean("showTranscript");

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.share).setOnClickListener(v -> share());
        findViewById(R.id.more).setOnClickListener(v -> moreMenu());
        title.setOnClickListener(v -> rename());
        findViewById(R.id.actAsk).setOnClickListener(v -> openTool(AskActivity.class));
        findViewById(R.id.actQuiz).setOnClickListener(v -> openTool(QuizActivity.class));
        findViewById(R.id.actCards).setOnClickListener(v -> openTool(FlashcardsActivity.class));
        findViewById(R.id.actPdf).setOnClickListener(v -> exportPdf());
        findViewById(R.id.actRedo).setOnClickListener(v -> chooseStyle());
        tabNotes.setOnClickListener(v -> {
            showTranscript = false;
            render();
        });
        tabTranscript.setOnClickListener(v -> {
            showTranscript = true;
            render();
        });
        retry.setOnClickListener(v -> {
            if (Ui.requireKey(this)) generate(Prefs.style(this));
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
        recBar.resume();
        NotesJob.setListener(onNotes);
        PendingJob.setListener(onNotes);
        if (lesson.pendingSec > 0 && !PendingJob.isRunning(id) && PendingJob.error(id) == null
                && Transcriber.availableEngine(this) != null) {
            PendingJob.start(this, id);
        }
        reload();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (lesson == null) return;
        recBar.pause();
        NotesJob.clearListener(onNotes);
        PendingJob.clearListener(onNotes);
        saveTranscript();
    }

    /** Saves transcript edits on top of the latest saved copy so finished notes are not overwritten. */
    private void saveTranscript() {
        if (NotesJob.isRunning(id) || PendingJob.isRunning(id)) return;
        String edited = transcript.getText().toString();
        Store.Lesson latest = Store.load(this, id);
        if (latest == null || edited.equals(latest.transcript)) return;
        lesson = Store.update(this, id, l -> l.transcript = edited);
    }

    private void reload() {
        Store.Lesson latest = Store.load(this, id);
        if (latest == null) {
            finish();
            return;
        }
        // Show transcript text that arrived in the background (saved audio being transcribed).
        String shown = transcript.getText().toString();
        if (!latest.transcript.equals(shown) && (shown.equals(lesson.transcript) || PendingJob.isRunning(id))) {
            transcript.setText(Highlights.highlight(this, latest.transcript));
        }
        lesson = latest;
        render();
    }

    private void render() {
        title.setText((lesson.pinned ? "📌 " : "") + lesson.title);
        meta.setText(lesson.meta());
        fav.setImageResource(lesson.favorite ? R.drawable.ic_star_filled : R.drawable.ic_star_outline);
        String pendingProgress = PendingJob.progress(id);
        String pendingError = PendingJob.error(id);
        if (pendingProgress != null) {
            pendingBanner.setText(pendingProgress + "\nThe notes are written when it's done.");
        } else if (lesson.pendingSec > 0) {
            pendingBanner.setText(Chunks.clock(lesson.pendingSec) + " of saved audio isn't transcribed yet. "
                    + (pendingError != null ? pendingError + " " : "") + "Tap to transcribe it now.");
        }
        pendingBanner.setVisibility(pendingProgress != null || lesson.pendingSec > 0 ? View.VISIBLE : View.GONE);
        tabNotes.setTextColor(getColor(showTranscript ? R.color.ink_soft : R.color.ink));
        tabTranscript.setTextColor(getColor(showTranscript ? R.color.ink : R.color.ink_soft));
        tabNotes.setBackgroundResource(showTranscript ? 0 : R.drawable.segment_on);
        tabTranscript.setBackgroundResource(showTranscript ? R.drawable.segment_on : 0);
        tabNotes.setElevation(showTranscript ? 0 : Ui.dp(this, 1));
        tabTranscript.setElevation(showTranscript ? Ui.dp(this, 1) : 0);

        boolean running = NotesJob.isRunning(id);
        String partial = NotesJob.partial(id);
        String error = NotesJob.error(id);
        boolean streaming = running && !partial.isEmpty();
        boolean overlay = !showTranscript && !streaming && (running || error != null || lesson.notes.isEmpty());

        transcript.setVisibility(showTranscript ? View.VISIBLE : View.GONE);
        notesScroll.setVisibility(!showTranscript && !overlay ? View.VISIBLE : View.GONE);
        busy.setVisibility(overlay ? View.VISIBLE : View.GONE);

        if (overlay) {
            spinner.setVisibility(running ? View.VISIBLE : View.GONE);
            retry.setVisibility(running ? View.GONE : View.VISIBLE);
            if (!running && lesson.notes.isEmpty() && (PendingJob.isRunning(id) || lesson.pendingSec > 0) && error == null) {
                spinner.setVisibility(PendingJob.isRunning(id) ? View.VISIBLE : View.GONE);
                retry.setVisibility(View.GONE);
                busyText.setText("The notes will be written once the saved audio is transcribed.");
            } else if (running) {
                busyText.setText(NotesJob.stage(id));
            } else if (error != null) {
                busyText.setText(error);
                retry.setText("Try again");
            } else {
                busyText.setText("No notes yet for this lesson.");
                retry.setText("Make notes");
            }
        } else if (!showTranscript) {
            String text = streaming ? partial : lesson.notes;
            if (!text.equals(renderedNotes)) {
                renderedNotes = text;
                notes.setText(Markdown.render(this, text));
                if (streaming) notesScroll.post(() -> notesScroll.fullScroll(View.FOCUS_DOWN));
            }
        }
    }

    private void generate(int style) {
        saveTranscript();
        NotesJob.start(this, id, style);
        showTranscript = false;
        renderedNotes = null;
        render();
    }

    private void openTool(Class<?> cls) {
        if (NotesJob.isRunning(id)) {
            Toast.makeText(this, "Wait for the notes to finish first.", Toast.LENGTH_SHORT).show();
            return;
        }
        saveTranscript();
        if (!Ui.requireKey(this)) return;
        startActivity(new Intent(this, cls).putExtra("id", id));
    }

    private void exportPdf() {
        if (lesson.notes.trim().isEmpty()) {
            Toast.makeText(this, "Make the notes first.", Toast.LENGTH_SHORT).show();
            return;
        }
        PdfExport.print(this, lesson.title, lesson.meta(), lesson.notes);
    }

    private void chooseStyle() {
        if (NotesJob.isRunning(id)) return;
        if (lesson.isMulti()) {
            if (Ui.requireKey(this)) generate(0);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Rewrite the notes as")
                .setItems(Prefs.STYLES, (d, which) -> {
                    if (Ui.requireKey(this)) generate(which);
                })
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

    private void moreMenu() {
        new AlertDialog.Builder(this)
                .setItems(new String[]{lesson.pinned ? "Unpin from the top" : "Pin to the top", "Edit tags", "Rename",
                        "Change subject", "Delete lesson"}, (d, which) -> {
                    if (which == 0) {
                        Store.update(this, id, l -> l.pinned = !l.pinned);
                        reload();
                    } else if (which == 1) editTags();
                    else if (which == 2) rename();
                    else if (which == 3) chooseSubject();
                    else confirmDelete();
                })
                .show();
    }

    private void chooseSubject() {
        List<String> items = new ArrayList<>();
        items.add("No subject");
        items.addAll(Prefs.subjects(this));
        items.add("New subject…");
        new AlertDialog.Builder(this)
                .setTitle("Subject")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == items.size() - 1) {
                        EditText name = Ui.field(this, "Subject name, e.g. Biology", false);
                        new AlertDialog.Builder(this)
                                .setTitle("New subject")
                                .setView(Ui.form(this, name))
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Add", (d2, w2) -> {
                                    String s = name.getText().toString().trim();
                                    if (s.isEmpty()) return;
                                    Prefs.addSubject(this, s);
                                    setSubject(s);
                                })
                                .show();
                    } else {
                        setSubject(which == 0 ? "" : items.get(which));
                    }
                })
                .show();
    }

    private void editTags() {
        EditText input = Ui.field(this, "e.g. midterm, chapter 4, review", false);
        input.setText(String.join(", ", lesson.tagList()));
        new AlertDialog.Builder(this)
                .setTitle("Tags")
                .setView(Ui.form(this, input, Ui.note(this, "Separate tags with commas. Search #tag on the lesson list to find them.")))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    List<String> tags = new ArrayList<>();
                    for (String t : input.getText().toString().split(",")) {
                        String tag = t.trim().replace("#", "").replaceAll("\\s+", "-").toLowerCase(java.util.Locale.getDefault());
                        if (!tag.isEmpty() && !tags.contains(tag)) tags.add(tag);
                    }
                    Store.update(this, id, l -> l.setTags(tags));
                    reload();
                })
                .show();
    }

    private void setSubject(String s) {
        Store.update(this, id, l -> l.subject = s);
        reload();
    }

    private void rename() {
        EditText input = Ui.field(this, "Lesson title", false);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setText(lesson.title);
        input.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this)
                .setTitle("Lesson title")
                .setView(Ui.form(this, input))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String t = input.getText().toString().trim();
                    if (t.isEmpty()) return;
                    Store.update(this, id, l -> l.title = t);
                    reload();
                })
                .show();
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this)
                .setMessage("Delete this lesson with its transcript, notes, quiz and flashcards?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    Store.delete(this, id);
                    lesson = null;
                    NotesJob.clearListener(onNotes);
                    recBar.pause();
                    finish();
                })
                .show();
    }
}
