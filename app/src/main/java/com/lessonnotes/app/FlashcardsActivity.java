package com.lessonnotes.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Flip-card flashcards written by Claude, saved with the lesson. */
public class FlashcardsActivity extends Activity {
    private static final class Card {
        String front, back;
    }

    private String id;
    private final List<Card> cards = new ArrayList<>();
    private int index;
    private boolean showingBack, generating, flipping;
    private RecBar recBar;

    private View deck, busy, spinner, retry, card;
    private TextView counter, side, cardText, busyText;
    private Button prev, next;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_flashcards);
        id = getIntent().getStringExtra("id");
        Store.Lesson lesson = id == null ? null : Store.load(this, id);
        if (lesson == null) {
            finish();
            return;
        }
        recBar = new RecBar(this);
        deck = findViewById(R.id.deck);
        busy = findViewById(R.id.busy);
        spinner = findViewById(R.id.spinner);
        retry = findViewById(R.id.retry);
        card = findViewById(R.id.card);
        counter = findViewById(R.id.counter);
        side = findViewById(R.id.side);
        cardText = findViewById(R.id.cardText);
        busyText = findViewById(R.id.busyText);
        prev = findViewById(R.id.prev);
        next = findViewById(R.id.next);
        ((TextView) findViewById(R.id.lessonTitle)).setText(lesson.title);
        card.setCameraDistance(12000 * getResources().getDisplayMetrics().density);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.newCards).setOnClickListener(v -> generate());
        findViewById(R.id.shuffle).setOnClickListener(v -> {
            if (cards.isEmpty()) return;
            Collections.shuffle(cards);
            index = 0;
            showCard();
        });
        retry.setOnClickListener(v -> generate());
        card.setOnClickListener(v -> flip());
        prev.setOnClickListener(v -> {
            if (index > 0) {
                index--;
                showCard();
            }
        });
        next.setOnClickListener(v -> {
            if (index < cards.size() - 1) {
                index++;
                showCard();
            }
        });

        if (load(lesson.cards)) showCard();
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
        cards.clear();
        if (json == null || json.isEmpty()) return false;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Card c = new Card();
                c.front = o.optString("front").trim();
                c.back = o.optString("back").trim();
                if (!c.front.isEmpty() && !c.back.isEmpty()) cards.add(c);
            }
        } catch (Exception e) {
            cards.clear();
        }
        index = 0;
        return !cards.isEmpty();
    }

    private void showCard() {
        deck.setVisibility(View.VISIBLE);
        busy.setVisibility(View.GONE);
        showingBack = false;
        card.setRotationY(0);
        fill();
        counter.setText("Card " + (index + 1) + " of " + cards.size());
        prev.setEnabled(index > 0);
        next.setEnabled(index < cards.size() - 1);
        prev.setAlpha(index > 0 ? 1f : 0.4f);
        next.setAlpha(index < cards.size() - 1 ? 1f : 0.4f);
    }

    private void fill() {
        Card c = cards.get(index);
        side.setText(showingBack ? "Answer" : "Question");
        cardText.setText(Markdown.render(this, showingBack ? c.back : c.front));
    }

    private void flip() {
        if (cards.isEmpty() || flipping) return;
        flipping = true;
        card.animate().rotationY(90).setDuration(140).withEndAction(() -> {
            showingBack = !showingBack;
            fill();
            card.setRotationY(-90);
            card.animate().rotationY(0).setDuration(140).withEndAction(() -> flipping = false).start();
        }).start();
    }

    private void generate() {
        if (generating) return;
        if (!Ui.requireKey(this)) {
            if (cards.isEmpty()) {
                deck.setVisibility(View.GONE);
                busy.setVisibility(View.VISIBLE);
                spinner.setVisibility(View.GONE);
                retry.setVisibility(View.VISIBLE);
                busyText.setText("Add your Claude API key in Settings to make flashcards.");
            }
            return;
        }
        Store.Lesson l = Store.load(this, id);
        if (l == null) {
            finish();
            return;
        }
        generating = true;
        deck.setVisibility(View.GONE);
        busy.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.VISIBLE);
        retry.setVisibility(View.GONE);
        busyText.setText("Claude is writing your flashcards…");

        String key = Prefs.apiKey(this);
        String model = Prefs.model(this);
        String instructions = Prefs.instructions(this, l.subject);
        Bg.run(() -> {
            try {
                JSONObject body = ClaudeClient.forceTool(
                        ClaudeClient.request(model, 8000, Prompts.flashcards(instructions), ClaudeClient.userMessage(Prompts.material(l))),
                        Prompts.flashcardsTool());
                ClaudeClient.Result r = ClaudeClient.send(key, model, body, null);
                JSONArray arr = r.toolInput == null ? null : r.toolInput.optJSONArray("cards");
                String json = arr == null ? "" : arr.toString();
                Bg.ui(() -> {
                    generating = false;
                    Store.addCost(this, id, r.cost);
                    if (!load(json)) {
                        Store.Lesson again = Store.load(this, id);
                        if (again != null && load(again.cards)) {
                            showCard();
                            return;
                        }
                        failed("Claude did not return usable flashcards. Try again.");
                        return;
                    }
                    Store.update(this, id, x -> x.cards = json);
                    showCard();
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
        deck.setVisibility(View.GONE);
        busy.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.GONE);
        retry.setVisibility(View.VISIBLE);
        busyText.setText(message);
    }
}
