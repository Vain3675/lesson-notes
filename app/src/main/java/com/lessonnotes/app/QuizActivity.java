package com.lessonnotes.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Quizzes written by Claude from a lesson: multiple choice, true/false, fill in the blank and short answer,
 * with practice and exam modes, retrying missed questions, and score history. Saved with the lesson.
 */
public class QuizActivity extends Activity {
    private static final class Q {
        String type = "mc", question = "", explanation = "", topic = "";
        List<String> options = new ArrayList<>();
        List<String> accepted = new ArrayList<>();
        int answer = -1;
    }

    private static final int[] COUNTS = {5, 10, 15, 20, 30};
    private static final String[] TYPES = {"mixed", "mc", "tf", "blank", "short"};
    private static final String[] TYPE_NAMES = {"Mixed", "Multiple choice", "True or false", "Fill in the blank", "Short answer"};
    private static final String[] LEVELS = {"easy", "medium", "hard"};
    private static final String[] LEVEL_NAMES = {"Easy", "Medium", "Hard (exam style)"};

    private String id;
    private Store.Lesson lesson;
    private final List<Q> questions = new ArrayList<>();
    private JSONObject settings = new JSONObject();
    /** The questions in this attempt (indexes into questions) and how each went. */
    private List<Integer> run = new ArrayList<>();
    private boolean[] right;
    private int index, score;
    private boolean answered, generating, exam, retrying;
    private RecBar recBar;

    private View busy, play, done, spinner, retry;
    private TextView busyText, progress, question, explanation, scoreView, scoreText, best, review;
    private LinearLayout options;
    private Button next, retryWrong;
    private ProgressBar bar;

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
        review = findViewById(R.id.review);
        options = findViewById(R.id.options);
        next = findViewById(R.id.next);
        retryWrong = findViewById(R.id.retryWrong);
        bar = findViewById(R.id.bar);
        ((TextView) findViewById(R.id.lessonTitle)).setText(lesson.title);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.newQuiz).setOnClickListener(v -> settingsDialog());
        findViewById(R.id.newQs).setOnClickListener(v -> settingsDialog());
        findViewById(R.id.retake).setOnClickListener(v -> startRun(allIndexes(), false));
        retryWrong.setOnClickListener(v -> {
            List<Integer> wrong = new ArrayList<>();
            for (int i = 0; i < run.size(); i++) if (!right[i]) wrong.add(run.get(i));
            startRun(wrong, true);
        });
        retry.setOnClickListener(v -> settingsDialog());
        next.setOnClickListener(v -> advance());

        if (load(lesson.quiz)) startRun(allIndexes(), false);
        else settingsDialog();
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

    // ---- loading and saving ----

    private boolean load(String json) {
        questions.clear();
        if (json == null || json.isEmpty()) return false;
        try {
            JSONArray arr;
            if (json.trim().startsWith("{")) {
                JSONObject o = new JSONObject(json);
                settings = o.optJSONObject("settings") != null ? o.optJSONObject("settings") : new JSONObject();
                arr = o.optJSONArray("questions");
            } else {
                arr = new JSONArray(json); // quizzes saved by version 2.x
            }
            parse(arr);
        } catch (Exception e) {
            questions.clear();
        }
        exam = settings.optBoolean("exam");
        return questions.size() >= 3;
    }

    private void parse(JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Q q = new Q();
            q.type = o.optString("type", "mc");
            q.question = o.optString("question").trim();
            q.explanation = o.optString("explanation").trim();
            q.topic = o.optString("topic").trim();
            q.answer = o.optInt("answer", -1);
            JSONArray opts = o.optJSONArray("options");
            if (opts != null) for (int j = 0; j < opts.length(); j++) q.options.add(opts.optString(j).trim());
            JSONArray acc = o.optJSONArray("accepted");
            if (acc != null) for (int j = 0; j < acc.length(); j++) if (!acc.optString(j).trim().isEmpty()) q.accepted.add(acc.optString(j).trim());
            if (q.question.isEmpty()) continue;
            boolean ok;
            switch (q.type) {
                case "tf":
                    if (q.options.size() != 2) {
                        q.options.clear();
                        q.options.add("True");
                        q.options.add("False");
                    }
                    ok = q.answer == 0 || q.answer == 1;
                    break;
                case "blank":
                case "short":
                    ok = !q.accepted.isEmpty();
                    break;
                default:
                    q.type = "mc";
                    ok = q.options.size() == 4 && q.answer >= 0 && q.answer < 4;
            }
            if (ok) questions.add(q);
        }
    }

    private String toJson() {
        JSONArray arr = new JSONArray();
        try {
            for (Q q : questions) {
                arr.put(new JSONObject().put("type", q.type).put("question", q.question).put("options", new JSONArray(q.options))
                        .put("answer", q.answer).put("accepted", new JSONArray(q.accepted)).put("explanation", q.explanation)
                        .put("topic", q.topic));
            }
            return new JSONObject().put("settings", settings).put("questions", arr).toString();
        } catch (Exception e) {
            return "";
        }
    }

    private List<Integer> allIndexes() {
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) all.add(i);
        return all;
    }

    private void show(View which) {
        busy.setVisibility(which == busy ? View.VISIBLE : View.GONE);
        play.setVisibility(which == play ? View.VISIBLE : View.GONE);
        done.setVisibility(which == done ? View.VISIBLE : View.GONE);
    }

    // ---- playing ----

    private void startRun(List<Integer> which, boolean isRetry) {
        if (which.isEmpty()) return;
        run = new ArrayList<>(which);
        retrying = isRetry;
        if (!exam || isRetry) Collections.shuffle(run);
        // Shuffle multiple-choice options each attempt so the answer isn't always in the same place.
        for (int i : run) {
            Q q = questions.get(i);
            if ("mc".equals(q.type)) {
                String correct = q.options.get(q.answer);
                Collections.shuffle(q.options);
                q.answer = q.options.indexOf(correct);
            }
        }
        right = new boolean[run.size()];
        index = 0;
        score = 0;
        showQuestion();
    }

    private Q current() { return questions.get(run.get(index)); }

    private void showQuestion() {
        show(play);
        answered = false;
        Q q = current();
        String mode = exam && !retrying ? "Exam   ·   " : retrying ? "Retry   ·   " : "";
        progress.setText(mode + "Question " + (index + 1) + " of " + run.size() + (exam && !retrying ? "" : "   ·   Score " + score));
        bar.setMax(run.size());
        bar.setProgress(index);
        question.setText(q.question);
        explanation.setVisibility(View.GONE);
        next.setVisibility(View.GONE);
        options.removeAllViews();
        switch (q.type) {
            case "blank": textAnswer(q, false); break;
            case "short": textAnswer(q, true); break;
            default:
                for (int i = 0; i < q.options.size(); i++) {
                    int choice = i;
                    Button btn = optionButton(q.options.get(i));
                    btn.setOnClickListener(v -> choose(choice));
                    options.addView(btn);
                }
        }
    }

    private Button optionButton(String text) {
        Button btn = new Button(this);
        btn.setAllCaps(false);
        btn.setText(text);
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
        return btn;
    }

    private void choose(int choice) {
        if (answered) return;
        answered = true;
        Q q = current();
        boolean ok = choice == q.answer;
        if (exam && !retrying) {
            record(ok);
            advance();
            return;
        }
        for (int i = 0; i < options.getChildCount(); i++) {
            View v = options.getChildAt(i);
            v.setEnabled(false);
            if (i == q.answer) v.setBackgroundResource(R.drawable.opt_correct);
            else if (i == choice) v.setBackgroundResource(R.drawable.opt_wrong);
        }
        record(ok);
        feedback(ok, null);
    }

    /** Fill-in-the-blank (checked automatically) or short answer (the student compares with a model answer). */
    private void textAnswer(Q q, boolean shortAnswer) {
        EditText input = Ui.field(this, shortAnswer ? "Your answer (optional)" : "Type the missing word or words", shortAnswer);
        input.setBackgroundResource(R.drawable.field);
        input.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
        options.addView(input);
        Button check = optionButton(shortAnswer ? "Show the answer" : "Check");
        check.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) check.getLayoutParams();
        lp.topMargin = Ui.dp(this, 10);
        options.addView(check);
        check.setOnClickListener(v -> {
            if (answered) return;
            answered = true;
            input.setEnabled(false);
            options.removeView(check);
            if (!shortAnswer) {
                boolean ok = matches(input.getText().toString(), q.accepted);
                record(ok);
                if (exam && !retrying) {
                    advance();
                    return;
                }
                feedback(ok, "Answer: " + q.accepted.get(0));
                return;
            }
            // Short answer: show the model answer, then the student marks themselves (no extra API cost).
            TextView model = new TextView(this);
            model.setText("Model answer: " + q.accepted.get(0));
            model.setTextColor(getColor(R.color.ink));
            model.setTextSize(15);
            model.setBackgroundResource(R.drawable.banner);
            model.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
            options.addView(model);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, Ui.dp(this, 10), 0, 0);
            Button got = optionButton("I got it");
            Button missed = optionButton("I missed it");
            for (Button btn : new Button[]{got, missed}) {
                btn.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
                p.leftMargin = btn == missed ? Ui.dp(this, 8) : 0;
                btn.setLayoutParams(p);
                row.addView(btn);
            }
            got.setBackgroundResource(R.drawable.opt_correct);
            missed.setBackgroundResource(R.drawable.opt_wrong);
            options.addView(row);
            View.OnClickListener grade = g -> {
                options.removeView(row);
                boolean ok = g == got;
                record(ok);
                if (exam && !retrying) advance();
                else feedback(ok, null);
            };
            got.setOnClickListener(grade);
            missed.setOnClickListener(grade);
        });
    }

    private void record(boolean ok) {
        right[index] = ok;
        if (ok) score++;
    }

    private void feedback(boolean ok, String extra) {
        Q q = current();
        SpannableStringBuilder sb = new SpannableStringBuilder(ok ? "Correct. " : "Not quite. ");
        sb.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (extra != null && !ok) sb.append(extra).append(". ");
        sb.append(q.explanation);
        explanation.setText(sb);
        explanation.setVisibility(View.VISIBLE);
        bar.setProgress(index + 1);
        progress.setText((retrying ? "Retry   ·   " : "") + "Question " + (index + 1) + " of " + run.size() + "   ·   Score " + score);
        next.setText(index + 1 >= run.size() ? "See my score" : "Next question");
        next.setVisibility(View.VISIBLE);
    }

    private void advance() {
        index++;
        if (index >= run.size()) showDone();
        else showQuestion();
    }

    /** Accepts small typos and differences in case, punctuation and articles. */
    private static boolean matches(String given, List<String> accepted) {
        String g = norm(given);
        if (g.isEmpty()) return false;
        for (String a : accepted) {
            String n = norm(a);
            if (n.equals(g)) return true;
            int allowed = n.length() > 8 ? 2 : n.length() > 4 ? 1 : 0;
            if (distance(n, g) <= allowed) return true;
        }
        return false;
    }

    private static String norm(String s) {
        String t = s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", " ").replaceAll("\\s+", " ").trim();
        return t.replaceAll("^(the|a|an) ", "");
    }

    private static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }

    private void showDone() {
        show(done);
        int n = run.size();
        scoreView.setText(score + " / " + n);
        double pct = (double) score / n;
        scoreText.setText(pct >= 0.9 ? "Excellent. You know this material." : pct >= 0.7 ? "Good work. Go over the ones you missed."
                : pct >= 0.5 ? "Getting there. Another pass will help." : "Worth another look at the notes, then try again.");

        int s = score;
        boolean full = !retrying && n == questions.size();
        String mode = exam ? "exam" : "practice";
        Store.Lesson l = Store.update(this, id, x -> {
            if (!full) return;
            x.quizBest = Math.max(x.quizBest, s);
            try {
                JSONArray h = x.quizHistory.isEmpty() ? new JSONArray() : new JSONArray(x.quizHistory);
                h.put(new JSONObject().put("t", System.currentTimeMillis()).put("score", s).put("total", n).put("mode", mode));
                while (h.length() > 30) h.remove(0);
                x.quizHistory = h.toString();
            } catch (Exception ignored) {
            }
        });
        StringBuilder info = new StringBuilder();
        if (l != null && l.quizBest >= 0) info.append("Best: ").append(l.quizBest).append(" / ").append(questions.size());
        if (l != null && !l.quizHistory.isEmpty()) {
            try {
                JSONArray h = new JSONArray(l.quizHistory);
                info.append("\n\nRecent attempts");
                for (int i = h.length() - 1; i >= Math.max(0, h.length() - 5); i--) {
                    JSONObject o = h.getJSONObject(i);
                    info.append("\n").append(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(o.getLong("t"))))
                            .append("   ").append(o.getInt("score")).append("/").append(o.getInt("total"))
                            .append("exam".equals(o.optString("mode")) ? "   exam" : "");
                }
            } catch (Exception ignored) {
            }
        }
        best.setText(info);

        int wrong = n - score;
        retryWrong.setVisibility(wrong > 0 ? View.VISIBLE : View.GONE);
        retryWrong.setText(wrong == 1 ? "Retry the one I missed" : "Retry the " + wrong + " I missed");

        // What was missed, with answers and explanations.
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 0; i < n; i++) {
            if (right[i]) continue;
            Q q = questions.get(run.get(i));
            if (sb.length() > 0) sb.append("\n\n");
            int st = sb.length();
            sb.append(q.question);
            sb.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            String answer = q.type.equals("mc") || q.type.equals("tf") ? q.options.get(q.answer) : q.accepted.get(0);
            sb.append("\nAnswer: ").append(answer).append("\n").append(q.explanation);
        }
        if (sb.length() > 0) sb.insert(0, "What to review\n\n");
        review.setText(sb);
        review.setVisibility(sb.length() > 0 ? View.VISIBLE : View.GONE);
    }

    // ---- generating ----

    private void settingsDialog() {
        if (generating) return;
        if (!Ui.requireKey(this)) {
            if (questions.isEmpty()) failed("Add your Claude API key in Settings to make a quiz.");
            return;
        }
        JSONObject last = Prefs.quizSettings(this);
        Spinner count = spinner(labels(COUNTS), indexOf(COUNTS, last.optInt("count", 10)));
        Spinner type = spinner(TYPE_NAMES, indexOf(TYPES, last.optString("type", "mixed")));
        Spinner level = spinner(LEVEL_NAMES, indexOf(LEVELS, last.optString("difficulty", "medium")));
        EditText topic = Ui.field(this, "Topic (optional), e.g. photosynthesis", false);
        CheckBox examBox = new CheckBox(this);
        examBox.setText("Exam simulation: no answers shown until the end");
        examBox.setChecked(last.optBoolean("exam"));
        TextView estimate = Ui.note(this, "");
        Runnable updateEstimate = () -> {
            int n = COUNTS[count.getSelectedItemPosition()];
            estimate.setText("Uses your Claude key: about " + Ui.money(estimateCost(n)).replace("≈ ", "") + " with "
                    + Prefs.model(this) + ". Retaking a saved quiz is free.");
        };
        updateEstimate.run();
        count.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long l) { updateEstimate.run(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        new AlertDialog.Builder(this)
                .setTitle("New quiz")
                .setView(Ui.form(this, Ui.label(this, "Questions"), count, Ui.label(this, "Type"), type,
                        Ui.label(this, "Difficulty"), level, Ui.label(this, "Focus"), topic, examBox, estimate))
                .setNegativeButton("Cancel", (d, w) -> {
                    if (questions.isEmpty()) finish();
                })
                .setOnCancelListener(d -> {
                    if (questions.isEmpty()) finish();
                })
                .setPositiveButton("Write quiz", (d, w) -> {
                    JSONObject s = new JSONObject();
                    try {
                        s.put("count", COUNTS[count.getSelectedItemPosition()]).put("type", TYPES[type.getSelectedItemPosition()])
                                .put("difficulty", LEVELS[level.getSelectedItemPosition()]).put("topic", topic.getText().toString().trim())
                                .put("exam", examBox.isChecked());
                    } catch (Exception ignored) {
                    }
                    Prefs.setQuizSettings(this, s);
                    generate(s);
                })
                .show();
    }

    private double estimateCost(int questionsWanted) {
        Store.Lesson l = Store.load(this, id);
        long in = (l == null ? 0 : Prompts.material(l).length()) / 4 + 1500;
        return ClaudeClient.cost(Prefs.model(this), in, 0, 0, questionsWanted * 170L + 200);
    }

    private Spinner spinner(String[] items, int selected) {
        Spinner sp = new Spinner(this);
        sp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, items));
        sp.setSelection(Math.max(0, selected));
        return sp;
    }

    private static String[] labels(int[] values) {
        String[] out = new String[values.length];
        for (int i = 0; i < values.length; i++) out[i] = String.valueOf(values[i]);
        return out;
    }

    private static int indexOf(int[] values, int v) {
        for (int i = 0; i < values.length; i++) if (values[i] == v) return i;
        return 1;
    }

    private static int indexOf(String[] values, String v) {
        for (int i = 0; i < values.length; i++) if (values[i].equals(v)) return i;
        return 0;
    }

    private void generate(JSONObject s) {
        if (generating) return;
        Store.Lesson l = Store.load(this, id);
        if (l == null) {
            finish();
            return;
        }
        generating = true;
        show(busy);
        spinner.setVisibility(View.VISIBLE);
        retry.setVisibility(View.GONE);
        busyText.setText("Claude is writing your quiz…");
        String key = Prefs.apiKey(this);
        String model = Prefs.model(this);
        String instructions = Prefs.instructions(this, l.subject);
        int count = s.optInt("count", 10);
        Bg.run(() -> {
            try {
                JSONObject body = ClaudeClient.forceTool(
                        ClaudeClient.request(model, Math.min(16000, count * 260 + 600),
                                Prompts.quiz(instructions, count, s.optString("type", "mixed"), s.optString("difficulty", "medium"), s.optString("topic")),
                                ClaudeClient.userMessage(Prompts.material(l))),
                        Prompts.quizTool());
                ClaudeClient.Result r = ClaudeClient.send(key, model, body, null);
                JSONArray arr = r.toolInput == null ? null : r.toolInput.optJSONArray("questions");
                Bg.ui(() -> {
                    generating = false;
                    Store.addCost(this, id, r.cost);
                    List<Q> before = new ArrayList<>(questions);
                    JSONObject beforeSettings = settings;
                    questions.clear();
                    parse(arr);
                    if (questions.size() < 3) {
                        questions.clear();
                        questions.addAll(before);
                        settings = beforeSettings;
                        failed("Claude did not return a usable quiz. Try again.");
                        return;
                    }
                    settings = s;
                    exam = s.optBoolean("exam");
                    String json = toJson();
                    Store.update(this, id, x -> {
                        x.quiz = json;
                        x.quizBest = -1;
                    });
                    startRun(allIndexes(), false);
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
        show(busy);
        spinner.setVisibility(View.GONE);
        retry.setVisibility(View.VISIBLE);
        ((Button) retry).setText("New quiz…");
        busyText.setText(message);
    }
}
