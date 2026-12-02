package com.lessonnotes.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/** Chat with Claude about one lesson. The conversation is saved with the lesson. */
public class AskActivity extends Activity {
    private static final String[] SUGGESTIONS = {
            "What will most likely be on the test?",
            "Explain the hardest part simply",
            "Give me a real-world example",
            "What should I review first?",
            "Quiz me with 3 quick questions"
    };

    private String id;
    private Store.Lesson lesson;
    private JSONArray history = new JSONArray();
    private LinearLayout messages;
    private ScrollView scroll;
    private EditText input;
    private View send;
    private View suggestBar;
    private boolean busy;
    private RecBar recBar;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_ask);
        id = getIntent().getStringExtra("id");
        lesson = id == null ? null : Store.load(this, id);
        if (lesson == null) {
            finish();
            return;
        }
        recBar = new RecBar(this);
        messages = findViewById(R.id.messages);
        scroll = findViewById(R.id.scroll);
        input = findViewById(R.id.input);
        send = findViewById(R.id.send);
        suggestBar = findViewById(R.id.suggestBar);
        ((TextView) findViewById(R.id.lessonTitle)).setText(lesson.title);

        try {
            if (!lesson.chat.isEmpty()) history = new JSONArray(lesson.chat);
        } catch (Exception ignored) {
            history = new JSONArray();
        }
        for (int i = 0; i < history.length(); i++) {
            JSONObject m = history.optJSONObject(i);
            if (m != null) bubble("user".equals(m.optString("role")), m.optString("text"));
        }
        scrollDown();

        LinearLayout suggestions = findViewById(R.id.suggestions);
        for (String s : SUGGESTIONS) {
            TextView chip = Ui.chip(this, s, false);
            chip.setOnClickListener(v -> {
                input.setText(s);
                ask();
            });
            suggestions.addView(chip);
        }
        updateSuggestions();

        findViewById(R.id.back).setOnClickListener(v -> finish());
        send.setOnClickListener(v -> ask());
        findViewById(R.id.clear).setOnClickListener(v -> {
            if (busy || history.length() == 0) return;
            new AlertDialog.Builder(this)
                    .setMessage("Clear this conversation?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear", (d, w) -> {
                        history = new JSONArray();
                        messages.removeAllViews();
                        Store.update(this, id, l -> l.chat = "");
                        updateSuggestions();
                    })
                    .show();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (recBar != null) recBar.resume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (recBar != null) recBar.pause();
    }

    private void updateSuggestions() {
        suggestBar.setVisibility(history.length() == 0 && !busy ? View.VISIBLE : View.GONE);
    }

    private TextView bubble(boolean user, CharSequence text) {
        TextView t = new TextView(this);
        t.setTextSize(16);
        t.setTextColor(getColor(user ? R.color.white : R.color.ink));
        t.setLineSpacing(Ui.dp(this, 3), 1f);
        t.setTextIsSelectable(true);
        t.setBackgroundResource(user ? R.drawable.bubble_user : R.drawable.bubble_ai);
        t.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        t.setText(user ? text : Markdown.render(this, text.toString()));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = user ? Gravity.END : Gravity.START;
        lp.topMargin = Ui.dp(this, 10);
        if (user) lp.leftMargin = Ui.dp(this, 48);
        else lp.rightMargin = Ui.dp(this, 24);
        t.setLayoutParams(lp);
        messages.addView(t);
        return t;
    }

    private void scrollDown() {
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void ask() {
        if (busy) return;
        String q = input.getText().toString().trim();
        if (q.isEmpty()) return;
        if (!Ui.requireKey(this)) return;
        if (lesson.transcript.trim().isEmpty()) {
            Toast.makeText(this, "This lesson has no transcript to ask about.", Toast.LENGTH_SHORT).show();
            return;
        }
        busy = true;
        send.setEnabled(false);
        send.setAlpha(0.5f);
        input.setText("");
        updateSuggestions();
        bubble(true, q);
        TextView answer = bubble(false, "…");
        scrollDown();

        JSONArray msgs = new JSONArray();
        int start = Math.max(0, history.length() - 20);
        if (start % 2 == 1) start++;
        for (int i = start; i < history.length(); i++) {
            JSONObject m = history.optJSONObject(i);
            msgs.put(ClaudeClient.message(m.optString("role"), m.optString("text")));
        }
        msgs.put(ClaudeClient.message("user", q));

        String key = Prefs.apiKey(this);
        String model = Prefs.model(this);
        Store.Lesson l = lesson;
        Bg.run(() -> {
            try {
                JSONObject body = ClaudeClient.request(model, 3000, Prompts.ask(l), msgs);
                long[] last = {0};
                ClaudeClient.Result r = ClaudeClient.send(key, model, body, soFar -> {
                    long now = SystemClock.uptimeMillis();
                    if (now - last[0] < 150) return;
                    last[0] = now;
                    Bg.ui(() -> {
                        answer.setText(Markdown.render(this, soFar));
                        scrollDown();
                    });
                });
                Bg.ui(() -> {
                    try {
                        history.put(new JSONObject().put("role", "user").put("text", q));
                        history.put(new JSONObject().put("role", "assistant").put("text", r.text));
                    } catch (Exception ignored) {
                    }
                    answer.setText(Markdown.render(this, r.text));
                    String chat = history.toString();
                    Store.update(this, id, x -> {
                        x.chat = chat;
                        x.costUsd += r.cost;
                    });
                    done();
                });
            } catch (Exception e) {
                Bg.ui(() -> {
                    answer.setText(Ui.errorText(e));
                    answer.setTextColor(getColor(R.color.rec_dark));
                    if (input.getText().length() == 0) input.setText(q);
                    done();
                });
            }
        });
    }

    private void done() {
        busy = false;
        send.setEnabled(true);
        send.setAlpha(1f);
        updateSuggestions();
        scrollDown();
    }
}
