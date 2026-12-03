package com.lessonnotes.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends Activity {
    private static final int PICK_FILE = 7;
    private static final int MAX_REVIEW_CHARS = 450_000;

    private final List<Store.Lesson> all = new ArrayList<>();
    private final List<Store.Lesson> shown = new ArrayList<>();
    /** Selected subject, or null for all. */
    private String filter;
    private static final String FAVORITES = "\u0000favorites";
    private String query = "";
    private RecBar recBar;
    private LinearLayout chips;
    private TextView empty;
    private ImageButton record;
    private TextView recordLabel;
    private final Runnable onNotes = this::refresh;
    private final Runnable onRecording = this::updateRecordButton;

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            if (v == null) v = getLayoutInflater().inflate(R.layout.row_lesson, parent, false);
            Store.Lesson l = shown.get(i);
            ((TextView) v.findViewById(R.id.title)).setText((l.pinned ? "📌 " : "") + (l.favorite ? "★ " : "") + l.title);
            String preview = l.preview();
            TextView pv = v.findViewById(R.id.preview);
            pv.setText(preview);
            pv.setVisibility(preview.isEmpty() ? View.GONE : View.VISIBLE);
            TextView subj = v.findViewById(R.id.subject);
            subj.setText(l.subject);
            subj.setVisibility(l.subject.isEmpty() ? View.GONE : View.VISIBLE);
            ((TextView) v.findViewById(R.id.meta)).setText(l.shortMeta());
            TextView status = v.findViewById(R.id.status);
            String state = NotesJob.isRunning(l.id) ? "Writing…" : PendingJob.isRunning(l.id) ? "Transcribing…"
                    : l.pendingSec > 0 ? "Audio waiting" : l.notes.isEmpty() ? "No notes" : "";
            status.setText(state);
            status.setVisibility(state.isEmpty() ? View.GONE : View.VISIBLE);
            return v;
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        recBar = new RecBar(this);
        chips = findViewById(R.id.chips);
        empty = findViewById(R.id.empty);
        record = findViewById(R.id.record);
        recordLabel = findViewById(R.id.recordLabel);
        if (b != null) filter = b.getString("filter");

        ListView list = findViewById(R.id.list);
        list.setEmptyView(empty);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, i, id) -> open(shown.get(i).id, false));

        findViewById(R.id.settings).setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.keyBanner).setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        record.setOnClickListener(v -> startActivity(new Intent(this, RecordActivity.class)));
        findViewById(R.id.importBtn).setOnClickListener(v -> importDialog());
        findViewById(R.id.review).setOnClickListener(v -> reviewDialog());
        ((EditText) findViewById(R.id.search)).addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b2, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b2, int c) {}
            @Override public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.getDefault());
                applyFilter();
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("filter", filter);
    }

    @Override
    protected void onResume() {
        super.onResume();
        NotesJob.setListener(onNotes);
        PendingJob.setListener(onNotes);
        LiveTranscribeService.setListener(onRecording);
        LiveTranscribeService.restoreVolume(this);
        if (Draft.recover(this) != null) {
            Toast.makeText(this, "A recording that was interrupted has been saved to your lessons.", Toast.LENGTH_LONG).show();
        }
        recBar.resume();
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        NotesJob.clearListener(onNotes);
        PendingJob.clearListener(onNotes);
        LiveTranscribeService.clearListener(onRecording);
        recBar.pause();
    }

    private void refresh() {
        all.clear();
        all.addAll(Store.all(this));
        buildChips();
        applyFilter();
        findViewById(R.id.keyBanner).setVisibility(Prefs.hasApiKey(this) ? View.GONE : View.VISIBLE);
        updateRecordButton();
    }

    private void updateRecordButton() {
        recordLabel.setText(LiveTranscribeService.isFinishing() ? "Saving…" : LiveTranscribeService.isRunning() ? "Recording" : "Record");
        recordLabel.setTextColor(getColor(LiveTranscribeService.isRunning() ? R.color.rec_dark : R.color.ink_soft));
        recBar.resume();
    }

    private List<String> subjects() {
        Set<String> s = new LinkedHashSet<>(Prefs.subjects(this));
        for (Store.Lesson l : all) if (!l.subject.isEmpty()) s.add(l.subject);
        return new ArrayList<>(s);
    }

    private void buildChips() {
        List<String> subjects = subjects();
        if (filter != null && !FAVORITES.equals(filter) && !subjects.contains(filter)) filter = null;
        chips.removeAllViews();
        TextView allChip = Ui.chip(this, "All", filter == null);
        allChip.setOnClickListener(v -> select(null));
        allChip.setOnLongClickListener(v -> {
            subjectMenu("");
            return true;
        });
        chips.addView(allChip);
        boolean anyFav = false;
        for (Store.Lesson l : all) anyFav |= l.favorite;
        if (anyFav || FAVORITES.equals(filter)) {
            TextView fav = Ui.chip(this, "★ Favourites", FAVORITES.equals(filter));
            fav.setOnClickListener(v -> select(FAVORITES));
            chips.addView(fav);
        }
        for (String s : subjects) {
            TextView c = Ui.chip(this, s, s.equals(filter));
            c.setOnClickListener(v -> select(s));
            c.setOnLongClickListener(v -> {
                subjectMenu(s);
                return true;
            });
            chips.addView(c);
        }
        TextView add = Ui.chip(this, "+ Subject", false);
        add.setOnClickListener(v -> subjectDialog(null));
        chips.addView(add);
    }

    private void select(String subject) {
        filter = subject;
        buildChips();
        applyFilter();
    }

    private void applyFilter() {
        shown.clear();
        for (Store.Lesson l : all) {
            if (FAVORITES.equals(filter) ? !l.favorite : filter != null && !filter.equals(l.subject)) continue;
            if (!query.isEmpty() && !matches(l)) continue;
            shown.add(l);
        }
        adapter.notifyDataSetChanged();
        if (all.isEmpty()) {
            empty.setText("No lessons yet.\nRecord one, or import a transcript, and Claude will write the notes.");
        } else if (!query.isEmpty()) {
            empty.setText("No lessons match \"" + query + "\".");
        } else if (FAVORITES.equals(filter)) {
            empty.setText("No favourites yet. Tap the star on a lesson to add it.");
        } else {
            empty.setText("No lessons in " + filter + " yet.\nTap and hold a subject for its flashcards and instructions.");
        }
    }

    /** Words must all appear somewhere in the lesson; "#tag" matches tags. */
    private boolean matches(Store.Lesson l) {
        Locale loc = Locale.getDefault();
        String hay = (l.title + "\n" + l.subject + "\n" + l.notes + "\n" + l.transcript).toLowerCase(loc);
        List<String> tags = l.tagList();
        for (String word : query.split("\\s+")) {
            if (word.isEmpty()) continue;
            if (word.startsWith("#")) {
                String t = word.substring(1);
                boolean tagHit = false;
                for (String tag : tags) tagHit |= tag.startsWith(t);
                if (!tagHit) return false;
            } else if (!hay.contains(word)) {
                boolean tagHit = false;
                for (String tag : tags) tagHit |= tag.contains(word);
                if (!tagHit) return false;
            }
        }
        return true;
    }

    /** Long-press on a subject (or All): study its flashcards, or edit its instructions. */
    private void subjectMenu(String s) {
        List<String> items = new ArrayList<>();
        items.add("Study flashcards" + (s.isEmpty() ? " from every lesson" : ""));
        if (!s.isEmpty()) {
            items.add("Instructions for Claude");
            items.add("Delete subject");
        }
        new AlertDialog.Builder(this)
                .setTitle(s.isEmpty() ? "All lessons" : s)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == 0) startActivity(new Intent(this, FlashcardsActivity.class).putExtra("subject", s));
                    else if (which == 1) editSubject(s);
                    else deleteSubject(s);
                })
                .show();
    }

    private void open(String id, boolean generate) {
        startActivity(new Intent(this, LessonActivity.class).putExtra("id", id).putExtra("generate", generate));
    }

    // ---- subjects ----

    /** Creates a subject, or edits the instructions of an existing one. */
    private void subjectDialog(String existing) {
        EditText name = Ui.field(this, "Subject name, e.g. Biology", false);
        EditText instr = Ui.field(this, "Optional: instructions for Claude, e.g. \"Always include formulas and units\"", true);
        if (existing != null) instr.setText(Prefs.instructions(this, existing));
        LinearLayout form = existing == null
                ? Ui.form(this, name, instr, Ui.note(this, "Instructions apply to notes, quizzes and flashcards for this subject."))
                : Ui.form(this, instr, Ui.note(this, "Instructions apply to notes, quizzes and flashcards for this subject."));
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(existing == null ? "New subject" : existing)
                .setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String s = existing != null ? existing : name.getText().toString().trim();
                    if (s.isEmpty()) {
                        Toast.makeText(this, "Give the subject a name.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Prefs.addSubject(this, s);
                    Prefs.setInstructions(this, s, instr.getText().toString().trim());
                    filter = s;
                    refresh();
                });
        if (existing != null) b.setNeutralButton("Delete subject", (d, w) -> deleteSubject(existing));
        b.show();
    }

    private void editSubject(String s) {
        subjectDialog(s);
    }

    private void deleteSubject(String s) {
        new AlertDialog.Builder(this)
                .setMessage("Delete the subject \"" + s + "\"? Its lessons are kept and moved to no subject.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    Prefs.removeSubject(this, s);
                    for (Store.Lesson l : all) {
                        if (s.equals(l.subject)) Store.update(this, l.id, x -> x.subject = "");
                    }
                    filter = null;
                    refresh();
                })
                .show();
    }

    // ---- import ----

    private void importDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Import a transcript")
                .setItems(new String[]{"Open a file (.txt, .srt, .vtt, .docx)", "Paste text"}, (d, which) -> {
                    if (which == 0) pickFile();
                    else pasteDialog();
                })
                .show();
    }

    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/*", "application/x-subrip",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/octet-stream"});
        try {
            startActivityForResult(i, PICK_FILE);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No file picker is available on this phone.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != PICK_FILE || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String subject = filter == null || FAVORITES.equals(filter) ? "" : filter;
        Toast.makeText(this, "Reading the file…", Toast.LENGTH_SHORT).show();
        Bg.run(() -> {
            try {
                Importer.Imported imp = Importer.read(this, uri);
                Store.Lesson l = Store.create(this, imp.title, imp.text, 0, subject, "import");
                Bg.ui(() -> open(l.id, true));
            } catch (Exception e) {
                Bg.ui(() -> new AlertDialog.Builder(this).setMessage(Ui.errorText(e)).setPositiveButton("OK", null).show());
            }
        });
    }

    private void pasteDialog() {
        EditText input = Ui.field(this, "Paste a transcript or any lesson text", true);
        input.setMinLines(6);
        new AlertDialog.Builder(this)
                .setTitle("Make notes from text")
                .setView(Ui.form(this, input))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Make notes", (d, w) -> {
                    String text = input.getText().toString().trim();
                    if (text.isEmpty()) {
                        Toast.makeText(this, "Nothing to make notes from.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    open(Store.create(this, "Imported transcript", text, 0, filter == null || FAVORITES.equals(filter) ? "" : filter, "import").id, true);
                })
                .show();
    }

    // ---- exam review ----

    private void reviewDialog() {
        List<Store.Lesson> candidates = new ArrayList<>();
        for (Store.Lesson l : all) {
            if (l.isMulti() || l.transcript.trim().isEmpty()) continue;
            if (FAVORITES.equals(filter) ? !l.favorite : filter != null && !filter.equals(l.subject)) continue;
            candidates.add(l);
        }
        if (candidates.isEmpty()) {
            Toast.makeText(this, filter == null || FAVORITES.equals(filter) ? "Record or import some lessons first." : "There are no lessons in " + filter + " yet.", Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[candidates.size()];
        boolean[] checked = new boolean[candidates.size()];
        for (int i = 0; i < labels.length; i++) {
            Store.Lesson l = candidates.get(i);
            labels[i] = l.title + "  (" + DateFormat.getDateInstance(DateFormat.SHORT).format(new Date(l.createdAt)) + ")";
            checked[i] = filter != null;
        }
        new AlertDialog.Builder(this)
                .setTitle(filter == null || FAVORITES.equals(filter) ? "Lessons to combine" : "Combine " + filter + " lessons")
                .setMultiChoiceItems(labels, checked, (d, which, on) -> checked[which] = on)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Next", (d, w) -> {
                    List<Store.Lesson> picked = new ArrayList<>();
                    for (int i = checked.length - 1; i >= 0; i--) if (checked[i]) picked.add(candidates.get(i));
                    if (picked.isEmpty()) {
                        Toast.makeText(this, "Choose at least one lesson.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("Make")
                            .setItems(new String[]{"Combined notes: one clean set of notes", "Exam review: key points, practice questions and answers"},
                                    (d2, which) -> createCombined(picked, which == 1))
                            .show();
                })
                .show();
    }

    private void createCombined(List<Store.Lesson> picked, boolean review) {
        if (picked.isEmpty()) {
            Toast.makeText(this, "Choose at least one lesson.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!Ui.requireKey(this)) return;
        StringBuilder sb = new StringBuilder();
        Set<String> subjects = new LinkedHashSet<>();
        for (Store.Lesson l : picked) {
            boolean useNotes = !l.notes.trim().isEmpty();
            sb.append("<lesson title=\"").append(l.title.replace("\"", "'")).append("\" date=\"")
                    .append(DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(l.createdAt))).append("\" contains=\"")
                    .append(useNotes ? "notes" : "transcript").append("\">\n")
                    .append(useNotes ? l.notes : l.transcript).append("\n</lesson>\n\n");
            subjects.add(l.subject);
        }
        if (sb.length() > MAX_REVIEW_CHARS) {
            Toast.makeText(this, "That is too much material for one review. Choose fewer lessons, or make notes for them first.", Toast.LENGTH_LONG).show();
            return;
        }
        String subject = subjects.size() == 1 ? subjects.iterator().next() : (filter == null || FAVORITES.equals(filter) ? "" : filter);
        String title = (review ? "Exam review" : "Combined notes") + (subject.isEmpty() ? "" : ": " + subject);
        open(Store.create(this, title, sb.toString().trim(), 0, subject, review ? "review" : "combined").id, true);
    }
}
