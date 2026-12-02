package com.lessonnotes.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A multiple-choice quiz written by Claude, saved with the lesson so it can be retaken. */
public class QuizActivity extends Activity {
    private static final class Q {
        String question, explanation;
        List<String> options = new ArrayList<>();
        int answer;
    }

    private String id;
    private Store.Lesson lesson;
    private final List<Q> questions = new ArrayList<>();
    private int index, score;
    private boolean answered, generating;
    private RecBar recBar;

    private View busy, play, done, spinner, retry;
    private TextView busyText, progress, question, explanation, scoreView, scoreText, best;
    private LinearLayout options;
    private ProgressBar bar;
    private Button next;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_quiz);
        id = getIntent().getStringExtra("id");
        lesson = id == null ? null : Store.load(this, id);
        if (lesson == null) {
            finish();
            return;
        }
        recBar = new RecBar(this);
        busy = findViewById(R.id.busy);
        play = findViewById(R.id.play);
        done = findViewById(R.id.done);
        spinner = findViewById(R.id.spinner);
        retry = findViewById(R.id.retry);
        busyText = findViewById(R.id.busyText);
        progress = findViewById(R.id.progress);
        question = findViewById(R.id.question);
        explanation = findViewById(R.id.explanation);
        scoreView = findViewById(R.id.score);
        scoreText = findViewById(R.id.scoreText);
        best = findViewById(R.id.best);
        options = findViewById(R.id.options);
        bar = findViewById(R.id.bar);
        next = findViewById(R.id.next);
        ((TextView) findViewById(R.id.lessonTitle)).setText(lesson.title);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.newQuiz).setOnClickListener(v -> generate());
        findViewById(R.id.newQs).setOnClickListener(v -> generate());
        findViewById(R.id.retake).setOnClickListener(v -> startQuiz());
        retry.setOnClickListener(v -> generate());
        next.setOnClickListener(v -> {
            index++;
            if (index >= questions.size()) showDone();
            else showQuestion();
        });

        if (load(lesson.quiz)) startQuiz();
        else generate();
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

    private boolean load(String json) {
        questions.clear();
        if (json == null || json.isEmpty()) return false;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Q q = new Q();
                q.question = o.optString("question").trim();
                q.explanation = o.optString("explanation").trim();
                q.answer = o.optInt("answer", -1);
                JSONArray opts = o.optJSONArray("options");
                if (opts != null) for (int j = 0; j < opts.length(); j++) q.options.add(opts.optString(j).trim());
                if (!q.question.isEmpty() && q.options.size() == 4 && q.answer >= 0 && q.answer < 4) questions.add(q);
            }
        } catch (Exception e) {
            questions.clear();
        }
        return questions.size() >= 3;
    }

    private static String toJson(List<Q> list) {
        JSONArray arr = new JSONArray();
        try {
            for (Q q : list) {
                arr.put(new JSONObject().put("question", q.question).put("options", new JSONArray(q.options))
                        .put("answer", q.answer).put("explanation", q.explanation));
            }
        } catch (Exception ignored) {
        }
        return arr.toString();
    }

    private void show(View which) {
        busy.setVisibility(which == busy ? View.VISIBLE : View.GONE);
        play.setVisibility(which == play ? View.VISIBLE : View.GONE);
        done.setVisibility(which == done ? View.VISIBLE : View.GONE);
    }

    private void startQuiz() {
        // Shuffle the options each attempt so the right answer is not always in the same place.
        for (Q q : questions) {
            String right = q.options.get(q.answer);
            Collections.shuffle(q.options);
            q.answer = q.options.indexOf(right);
        }
        index = 0;
        score = 0;
        showQuestion();
    }

    private void showQuestion() {
        show(play);
        answered = false;
        Q q = questions.get(index);
        progress.setText("Question " + (index + 1) + " of " + questions.size() + "   ·   Score " + score);
        bar.setMax(questions.size());
        bar.setProgress(index);
        question.setText(q.question);
        explanation.setVisibility(View.GONE);
        next.setVisibility(View.GONE);
        options.removeAllViews();
        for (int i = 0; i < q.options.size(); i++) {
            int choice = i;
            Button btn = new Button(this);
            btn.setAllCaps(false);
            btn.setText(q.options.get(i));
            btn.setTextSize(16);
            btn.setTextColor(getColor(R.color.ink));
            btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            btn.setBackgroundResource(R.drawable.opt_default);
            btn.setStateListAnimator(null);
            btn.setPadding(Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 16));
            btn.setMinHeight(Ui.dp(this, 52));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Ui.dp(this, 10);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> answer(choice));
            options.addView(btn);
        }
    }

    private void answer(int choice) {
        if (answered) return;
        answered = true;
        Q q = questions.get(index);
        boolean right = choice == q.answer;
        if (right) score++;
        for (int i = 0; i < options.getChildCount(); i++) {
            View v = options.getChildAt(i);
            v.setEnabled(false);
            if (i == q.answer) v.setBackgroundResource(R.drawable.opt_correct);
            else if (i == choice) v.setBackgroundResource(R.drawable.opt_wrong);
        }
        progress.setText("Question " + (index + 1) + " of " + questions.size() + "   ·   Score " + score);
        bar.setProgress(index + 1);
        explanation.setText((right ? "Correct. " : "Not quite. ") + q.explanation);
        explanation.setVisibility(View.VISIBLE);
        next.setText(index + 1 >= questions.size() ? "See my score" : "Next question");
        next.setVisibility(View.VISIBLE);
    }

    private void showDone() {
        show(done);
        int n = questions.size();
        scoreView.setText(score + " / " + n);
        double pct = (double) score / n;
        scoreText.setText(pct >= 0.9 ? "Excellent. You know this lesson." : pct >= 0.7 ? "Good work. Review the ones you missed."
                : pct >= 0.5 ? "Getting there. Another pass will help." : "Worth another look at the notes, then try again.");
        int s = score;
        Store.Lesson l = Store.update(this, id, x -> x.quizBest = Math.max(x.quizBest, s));
        int top = l == null ? s : l.quizBest;
        best.setText("Best score: " + top + " / " + n);
    }

    private void generate() {
        if (generating) return;
        if (!Ui.requireKey(this)) {
            if (questions.isEmpty()) {
                show(busy);
                spinner.setVisibility(View.GONE);
                retry.setVisibility(View.VISIBLE);
                busyText.setText("Add your Claude API key in Settings to make a quiz.");
            }
            return;
        }
        generating = true;
        show(busy);
        spinner.setVisibility(View.VISIBLE);
        retry.setVisibility(View.GONE);
        busyText.setText("Claude is writing your quiz…");

        Store.Lesson l = Store.load(this, id);
        if (l == null) {
            finish();
            return;
        }
        String key = Prefs.apiKey(this);
        String model = Prefs.model(this);
        String instructions = Prefs.instructions(this, l.subject);
        Bg.run(() -> {
            try {
                JSONObject body = ClaudeClient.forceTool(
                        ClaudeClient.request(model, 8000, Prompts.quiz(instructions), ClaudeClient.userMessage(Prompts.material(l))),
                        Prompts.quizTool());
                ClaudeClient.Result r = ClaudeClient.send(key, model, body, null);
                JSONArray arr = r.toolInput == null ? null : r.toolInput.optJSONArray("questions");
                String json = arr == null ? "" : arr.toString();
                Bg.ui(() -> {
                    generating = false;
                    Store.addCost(this, id, r.cost);
                    if (!load(json)) {
                        failed("Claude did not return a usable quiz. Try again.");
                        return;
                    }
                    String clean = toJson(questions);
                    Store.update(this, id, x -> {
                        x.quiz = clean;
                        x.quizBest = -1;
                    });
                    startQuiz();
                });
            } catch (Exception e) {
                Bg.ui(() -> {
                    generating = false;
                    failed(Ui.errorText(e));
                });
            }
        });
    }

    private void failed(String message) {
        if (!questions.isEmpty() && message.startsWith("Claude did not")) {
            startQuiz();
            return;
        }
        show(busy);
        spinner.setVisibility(View.GONE);
        retry.setVisibility(View.VISIBLE);
        busyText.setText(message);
    }
}
