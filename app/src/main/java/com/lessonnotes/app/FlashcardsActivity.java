package com.lessonnotes.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Flashcards with spaced repetition. Opened for one lesson (extra "id") or for every lesson in a
 * subject (extra "subject"). Cards can be starred, edited, reversed, exported and imported (Anki-style
 * tab-separated text), and Claude can write more.
 */
public class FlashcardsActivity extends Activity {
    private static final int EXPORT = 11, IMPORT = 12;
    private static final int NEW_PER_SESSION = 20;
    private static final String REVIEW = "review", ALL = "all", STARRED = "starred";

    private String id;      // lesson mode
    private String subject; // subject-deck mode
    private String title = "";
    private final List<Srs.Card> cards = new ArrayList<>();
    /** Lessons whose cards are loaded, so a lesson whose last card is deleted is still saved. */
    private final Set<String> deckLessons = new HashSet<>();
    private final List<Srs.Card> session = new ArrayList<>();
    private Srs.Card current;
    private String mode = REVIEW;
    private boolean reverse, showingBack, generating, flipping;
    private RecBar recBar;

    private View deck, busy, spinner, card, rateRow;
    private TextView counter, side, cardText, busyText, hint;
    private Button showAnswer, retry, retry2, again, hard, good, easy;
    private ImageButton starBtn;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_flashcards);
        id = getIntent().getStringExtra("id");
        subject = getIntent().getStringExtra("subject");
        recBar = new RecBar(this);
        deck = findViewById(R.id.deck);
        busy = findViewById(R.id.busy);
        spinner = findViewById(R.id.spinner);
        card = findViewById(R.id.card);
        rateRow = findViewById(R.id.rateRow);
        counter = findViewById(R.id.counter);
        side = findViewById(R.id.side);
        cardText = findViewById(R.id.cardText);
        busyText = findViewById(R.id.busyText);
        hint = findViewById(R.id.hint);
        showAnswer = findViewById(R.id.showAnswer);
        retry = findViewById(R.id.retry);
        retry2 = findViewById(R.id.retry2);
        again = findViewById(R.id.again);
        hard = findViewById(R.id.hard);
        good = findViewById(R.id.good);
        easy = findViewById(R.id.easy);
        starBtn = findViewById(R.id.starBtn);
        card.setCameraDistance(12000 * getResources().getDisplayMetrics().density);

        if (!loadCards()) {
            finish();
            return;
        }
        ((TextView) findViewById(R.id.lessonTitle)).setText(title);
        if (subject != null) ((TextView) findViewById(R.id.deckTitle)).setText("Flashcards: " + (subject.isEmpty() ? "all lessons" : subject));

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.moreBtn).setOnClickListener(v -> moreMenu());
        findViewById(R.id.editBtn).setOnClickListener(v -> {
            if (current != null) editCard(current);
        });
        starBtn.setOnClickListener(v -> {
            if (current == null) return;
            current.star = !current.star;
            save();
            updateStar();
        });
        card.setOnClickListener(v -> flip());
        showAnswer.setOnClickListener(v -> flip());
        again.setOnClickListener(v -> rate(Srs.AGAIN));
        hard.setOnClickListener(v -> rate(Srs.HARD));
        good.setOnClickListener(v -> rate(Srs.GOOD));
        easy.setOnClickListener(v -> rate(Srs.EASY));

        if (cards.isEmpty() && id != null) generate(false);
        else startSession(REVIEW);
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

    private boolean loadCards() {
        cards.clear();
        if (subject != null) {
            int lessons = 0;
            for (Store.Lesson l : Store.all(this)) {
                if (!subject.isEmpty() && !subject.equals(l.subject)) continue;
                List<Srs.Card> cs = Srs.parse(l.cards, l.id);
                if (!cs.isEmpty()) {
                    lessons++;
                    deckLessons.add(l.id);
                }
                cards.addAll(cs);
            }
            title = cards.size() + " cards from " + lessons + (lessons == 1 ? " lesson" : " lessons");
            return true;
        }
        Store.Lesson l = id == null ? null : Store.load(this, id);
        if (l == null) return false;
        title = l.title;
        cards.addAll(Srs.parse(l.cards, l.id));
        return true;
    }

    /** Writes every card back to the lesson it belongs to. */
    private void save() {
        Map<String, List<Srs.Card>> byLesson = new LinkedHashMap<>();
        for (Srs.Card c : cards) byLesson.computeIfAbsent(c.lessonId, k -> new ArrayList<>()).add(c);
        if (id != null) byLesson.putIfAbsent(id, new ArrayList<>());
        for (String lessonId : deckLessons) byLesson.putIfAbsent(lessonId, new ArrayList<>());
        for (Map.Entry<String, List<Srs.Card>> e : byLesson.entrySet()) {
            if (e.getKey() == null) continue;
            String json = Srs.toJson(e.getValue());
            Store.update(this, e.getKey(), x -> x.cards = json);
        }
    }

    // ---- studying ----

    private void startSession(String m) {
        mode = m;
        session.clear();
        long now = System.currentTimeMillis();
        if (REVIEW.equals(mode)) {
            List<Srs.Card> due = new ArrayList<>(), fresh = new ArrayList<>();
            for (Srs.Card c : cards) {
                if (c.isDue(now)) due.add(c);
                else if (!c.seen && fresh.size() < NEW_PER_SESSION) fresh.add(c);
            }
            due.sort((a, c) -> Long.compare(a.due, c.due));
            session.addAll(due);
            session.addAll(fresh);
        } else {
            for (Srs.Card c : cards) if (ALL.equals(mode) || c.star) session.add(c);
        }
        next();
    }

    private void next() {
        if (session.isEmpty()) {
            current = null;
            finishedMessage();
            return;
        }
        current = session.remove(0);
        showingBack = false;
        card.setRotationY(0);
        deck.setVisibility(View.VISIBLE);
        busy.setVisibility(View.GONE);
        fill();
        showAnswer.setVisibility(View.VISIBLE);
        rateRow.setVisibility(View.GONE);
        updateStar();
        updateCounter();
    }

    private void updateCounter() {
        long now = System.currentTimeMillis();
        int learned = 0, starred = 0;
        for (Srs.Card c : cards) {
            if (c.learned()) learned++;
            if (c.star) starred++;
        }
        String m = REVIEW.equals(mode) ? "Review" : ALL.equals(mode) ? "All cards" : "Starred";
        counter.setText(m + (reverse ? " (reversed)" : "") + "   ·   " + (session.size() + (current != null ? 1 : 0)) + " left   ·   "
                + learned + " learned" + (starred > 0 ? "   ·   " + starred + " ★" : ""));
    }

    private void updateStar() {
        starBtn.setImageResource(current != null && current.star ? R.drawable.ic_star_filled : R.drawable.ic_star_outline);
    }

    private void fill() {
        if (current == null) return;
        boolean front = showingBack == reverse;
        side.setText(showingBack ? "Answer" : "Question");
        cardText.setText(Markdown.render(this, front ? current.front : current.back));
        hint.setVisibility(showingBack ? View.GONE : View.VISIBLE);
    }

    private void flip() {
        if (current == null || flipping) return;
        flipping = true;
        card.animate().rotationY(90).setDuration(130).withEndAction(() -> {
            showingBack = !showingBack;
            fill();
            card.setRotationY(-90);
            card.animate().rotationY(0).setDuration(130).withEndAction(() -> flipping = false).start();
            showAnswer.setVisibility(showingBack ? View.GONE : View.VISIBLE);
            rateRow.setVisibility(showingBack ? View.VISIBLE : View.GONE);
            if (showingBack) labelRatings();
        }).start();
    }

    private void labelRatings() {
        again.setText("Again\n" + Srs.label(Srs.nextDueIn(current, Srs.AGAIN)));
        hard.setText("Hard\n" + Srs.label(Srs.nextDueIn(current, Srs.HARD)));
        good.setText("Good\n" + Srs.label(Srs.nextDueIn(current, Srs.GOOD)));
        easy.setText("Easy\n" + Srs.label(Srs.nextDueIn(current, Srs.EASY)));
    }

    private void rate(int grade) {
        if (current == null) return;
        Srs.rate(current, grade, System.currentTimeMillis());
        // Cards you missed come back at the end of this session.
        if (grade == Srs.AGAIN) session.add(current);
        save();
        next();
    }

    private void finishedMessage() {
        deck.setVisibility(View.GONE);
        busy.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.GONE);
        if (cards.isEmpty()) {
            busyText.setText(subject != null ? "No flashcards in this subject yet. Open a lesson and tap Flashcards to make some."
                    : "No flashcards yet.");
            retry.setVisibility(id != null ? View.VISIBLE : View.GONE);
            retry.setText("Write flashcards with Claude");
            retry.setOnClickListener(v -> generate(false));
            retry2.setVisibility(View.GONE);
            return;
        }
        long next = Long.MAX_VALUE;
        for (Srs.Card c : cards) if (c.seen) next = Math.min(next, c.due);
        String when = next == Long.MAX_VALUE ? "" : " Next review: "
                + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new java.util.Date(next)) + ".";
        busyText.setText(REVIEW.equals(mode) ? "All caught up." + when : "You've gone through every card." + when);
        retry.setVisibility(View.VISIBLE);
        retry.setText("Study all cards anyway");
        retry.setOnClickListener(v -> startSession(ALL));
        boolean anyStar = false;
        for (Srs.Card c : cards) anyStar |= c.star;
        retry2.setVisibility(anyStar ? View.VISIBLE : View.GONE);
        retry2.setText("Starred cards only");
        retry2.setOnClickListener(v -> startSession(STARRED));
    }

    // ---- menu ----

    private void moreMenu() {
        List<String> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        items.add("Review due cards");
        actions.add(() -> startSession(REVIEW));
        items.add("Study all cards");
        actions.add(() -> startSession(ALL));
        items.add("Starred cards only");
        actions.add(() -> startSession(STARRED));
        items.add(reverse ? "Show the question side first" : "Reverse: show the answer side first");
        actions.add(() -> {
            reverse = !reverse;
            showingBack = false;
            fill();
            updateCounter();
        });
        items.add("Shuffle");
        actions.add(() -> {
            if (current != null) session.add(0, current);
            Collections.shuffle(session);
            next();
        });
        if (id != null) {
            items.add("Add a card");
            actions.add(() -> editCard(null));
            items.add("Write more cards with Claude");
            actions.add(() -> generate(true));
            items.add("Import cards from a file");
            actions.add(this::pickImport);
        }
        items.add("Export as a file (Anki-compatible)");
        actions.add(this::pickExport);
        new AlertDialog.Builder(this)
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void editCard(Srs.Card existing) {
        EditText front = Ui.field(this, "Front (question or term)", true);
        EditText back = Ui.field(this, "Back (answer)", true);
        front.setMinLines(2);
        back.setMinLines(2);
        if (existing != null) {
            front.setText(existing.front);
            back.setText(existing.back);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(existing == null ? "New card" : "Edit card")
                .setView(Ui.form(this, Ui.label(this, "Front"), front, Ui.label(this, "Back"), back))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String f = front.getText().toString().trim(), bk = back.getText().toString().trim();
                    if (f.isEmpty() || bk.isEmpty()) {
                        Toast.makeText(this, "A card needs both sides.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (existing == null) {
                        Srs.Card c = new Srs.Card();
                        c.front = f;
                        c.back = bk;
                        c.lessonId = id;
                        cards.add(c);
                        session.add(0, c);
                        if (current != null) session.add(1, current);
                        save();
                        next();
                    } else {
                        existing.front = f;
                        existing.back = bk;
                        save();
                        fill();
                    }
                });
        if (existing != null) {
            b.setNeutralButton("Delete card", (d, w) -> new AlertDialog.Builder(this)
                    .setMessage("Delete this card?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete", (d2, w2) -> {
                        cards.remove(existing);
                        session.remove(existing);
                        save();
                        next();
                    })
                    .show());
        }
        b.show();
    }

    // ---- export and import ----

    private void pickExport() {
        if (cards.isEmpty()) return;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, (subject != null ? (subject.isEmpty() ? "All" : subject) : title).replaceAll("[\\\\/:*?\"<>|]", " ") + " flashcards.txt");
        try {
            startActivityForResult(i, EXPORT);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No file app is available to save the file.", Toast.LENGTH_LONG).show();
        }
    }

    private void pickImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/*", "application/octet-stream"});
        try {
            startActivityForResult(i, IMPORT);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No file picker is available on this phone.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (code == EXPORT) {
            StringBuilder sb = new StringBuilder();
            for (Srs.Card c : cards) sb.append(tsv(c.front)).append('\t').append(tsv(c.back)).append('\n');
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new java.io.IOException();
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                Toast.makeText(this, "Exported " + cards.size() + " cards. Anki can import this file.", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(this, "The file could not be saved.", Toast.LENGTH_LONG).show();
            }
        } else if (code == IMPORT) {
            int added = 0;
            Set<String> have = fronts();
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException();
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                String line;
                while ((line = r.readLine()) != null && added < 2000) {
                    if (line.startsWith("#") || line.trim().isEmpty()) continue;
                    String[] parts = line.split("\t", -1);
                    if (parts.length < 2) parts = line.split(";", 2);
                    if (parts.length < 2) parts = line.split(",", 2);
                    if (parts.length < 2) continue;
                    String f = untsv(parts[0]), bk = untsv(parts[1]);
                    if (f.isEmpty() || bk.isEmpty() || !have.add(key(f))) continue;
                    Srs.Card c = new Srs.Card();
                    c.front = f;
                    c.back = bk;
                    c.lessonId = id;
                    cards.add(c);
                    added++;
                }
            } catch (Exception e) {
                Toast.makeText(this, "That file could not be read.", Toast.LENGTH_LONG).show();
                return;
            }
            save();
            Toast.makeText(this, added == 0 ? "No new cards found in that file." : "Imported " + added + " cards.", Toast.LENGTH_LONG).show();
            startSession(REVIEW);
        }
    }

    private static String tsv(String s) {
        return s.replace("\t", " ").replace("\r", "").replace("\n", "<br>");
    }

    private static String untsv(String s) {
        String t = s.trim();
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) t = t.substring(1, t.length() - 1).replace("\"\"", "\"");
        return t.replace("<br>", "\n").replace("<br/>", "\n").replaceAll("<[^>]+>", "").trim();
    }

    private static String key(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private Set<String> fronts() {
        Set<String> s = new HashSet<>();
        for (Srs.Card c : cards) s.add(key(c.front));
        return s;
    }

    // ---- writing cards with Claude ----

    private void generate(boolean more) {
        if (generating || id == null) return;
        if (!Ui.requireKey(this)) {
            if (cards.isEmpty()) {
                deck.setVisibility(View.GONE);
                busy.setVisibility(View.VISIBLE);
                spinner.setVisibility(View.GONE);
                retry.setVisibility(View.GONE);
                retry2.setVisibility(View.GONE);
                busyText.setText("Add your Claude API key in Settings to make flashcards.");
            }
            return;
        }
        Store.Lesson l = Store.load(this, id);
        if (l == null) {
            finish();
            return;
        }
        long in = Prompts.material(l).length() / 4 + 1500;
        double est = ClaudeClient.cost(Prefs.model(this), in, 0, 0, 3000);
        String estText = "Uses your Claude key: about " + Ui.money(est).replace("≈ ", "") + ".";
        if (more) {
            new AlertDialog.Builder(this)
                    .setTitle("Write more cards")
                    .setMessage("Claude will add cards for anything not already covered. Your progress on existing cards is kept. " + estText)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Write cards", (d, w) -> runGenerate(l, true))
                    .show();
        } else {
            runGenerate(l, false);
        }
    }

    private void runGenerate(Store.Lesson l, boolean more) {
        generating = true;
        deck.setVisibility(View.GONE);
        busy.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.VISIBLE);
        retry.setVisibility(View.GONE);
        retry2.setVisibility(View.GONE);
        busyText.setText("Claude is writing your flashcards…");
        String key = Prefs.apiKey(this);
        String model = Prefs.model(this);
        String instructions = Prefs.instructions(this, l.subject);
        StringBuilder existing = new StringBuilder();
        if (more) for (Srs.Card c : cards) existing.append("- ").append(c.front).append('\n');
        Bg.run(() -> {
            try {
                String user = Prompts.material(l) + (existing.length() > 0
                        ? "\n\nThese cards already exist; don't repeat them, add only what's missing:\n" + existing : "");
                JSONObject body = ClaudeClient.forceTool(
                        ClaudeClient.request(model, 8000, Prompts.flashcards(instructions), ClaudeClient.userMessage(user)),
                        Prompts.flashcardsTool());
                ClaudeClient.Result r = ClaudeClient.send(key, model, body, null);
                JSONArray arr = r.toolInput == null ? null : r.toolInput.optJSONArray("cards");
                Bg.ui(() -> {
                    generating = false;
                    Store.addCost(this, id, r.cost);
                    Set<String> have = fronts();
                    int added = 0;
                    for (Srs.Card c : Srs.parse(arr == null ? "" : arr.toString(), id)) {
                        if (have.add(key(c.front))) {
                            cards.add(c);
                            added++;
                        }
                    }
                    if (added == 0 && cards.isEmpty()) {
                        deck.setVisibility(View.GONE);
                        busy.setVisibility(View.VISIBLE);
                        spinner.setVisibility(View.GONE);
                        retry.setVisibility(View.VISIBLE);
                        retry.setText("Try again");
                        retry.setOnClickListener(v -> generate(false));
                        busyText.setText("Claude did not return usable flashcards. Try again.");
                        return;
                    }
                    save();
                    if (more) Toast.makeText(this, added == 0 ? "No new cards were needed." : "Added " + added + " cards.", Toast.LENGTH_LONG).show();
                    startSession(REVIEW);
                });
            } catch (Exception e) {
                Bg.ui(() -> {
                    generating = false;
                    deck.setVisibility(View.GONE);
                    busy.setVisibility(View.VISIBLE);
                    spinner.setVisibility(View.GONE);
                    retry.setVisibility(View.VISIBLE);
                    retry.setText(cards.isEmpty() ? "Try again" : "Back to my cards");
                    retry.setOnClickListener(v -> {
                        if (cards.isEmpty()) generate(false);
                        else startSession(REVIEW);
                    });
                    busyText.setText(Ui.errorText(e));
                });
            }
        });
    }
}
