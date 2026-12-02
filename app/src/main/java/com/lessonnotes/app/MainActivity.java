package com.lessonnotes.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private final List<Store.Lesson> lessons = new ArrayList<>();
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return lessons.size(); }
        @Override public Object getItem(int i) { return lessons.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            if (v == null) v = getLayoutInflater().inflate(R.layout.row_lesson, parent, false);
            Store.Lesson l = lessons.get(i);
            ((TextView) v.findViewById(R.id.title)).setText(l.title);
            String state = NotesJob.isRunning(l.id) ? "  ·  working…" : l.notes.isEmpty() ? "  ·  no notes yet" : "";
            ((TextView) v.findViewById(R.id.meta)).setText(l.meta() + state);
            return v;
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);

        ListView list = findViewById(R.id.list);
        list.setEmptyView(findViewById(R.id.empty));
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, i, id) -> open(lessons.get(i).id, false));

        findViewById(R.id.settings).setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.keyBanner).setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.record).setOnClickListener(v -> startActivity(new Intent(this, RecordActivity.class)));
        findViewById(R.id.paste).setOnClickListener(v -> pasteDialog());
    }

    @Override
    protected void onResume() {
        super.onResume();
        NotesJob.setListener(this::refresh);
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        NotesJob.setListener(null);
    }

    private void refresh() {
        lessons.clear();
        lessons.addAll(Store.all(this));
        adapter.notifyDataSetChanged();
        findViewById(R.id.keyBanner).setVisibility(Prefs.ready(this) ? View.GONE : View.VISIBLE);
        ((TextView) findViewById(R.id.record)).setText(RecordService.isActive() ? "Return to recording" : "Record a lesson");
    }

    private void open(String id, boolean generate) {
        startActivity(new Intent(this, LessonActivity.class).putExtra("id", id).putExtra("generate", generate));
    }

    private void pasteDialog() {
        EditText input = new EditText(this);
        input.setHint("Paste a transcript or any lesson text");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMinLines(6);
        input.setMaxLines(12);
        input.setGravity(Gravity.TOP);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this)
                .setTitle("Make notes from text")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Make notes", (d, w) -> {
                    String text = input.getText().toString().trim();
                    if (text.isEmpty()) {
                        Toast.makeText(this, "Nothing to make notes from.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    open(Store.create(this, text, 0).id, true);
                })
                .show();
    }
}
