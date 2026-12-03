package com.lessonnotes.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Offline spaced repetition (a simplified SM-2, the algorithm behind Anki's original scheduler).
 * Each card remembers how easy it is and when it's next due; good answers push it further out.
 */
final class Srs {
    static final long MINUTE = 60_000L;
    static final long DAY = 24 * 60 * MINUTE;
    static final int AGAIN = 0, HARD = 1, GOOD = 2, EASY = 3;

    static final class Card {
        String front = "", back = "";
        boolean star, seen;
        double ease = 2.5;
        int interval, reps, lapses;
        long due;
        /** The lesson this card belongs to (not saved; used by subject decks). */
        String lessonId;

        boolean isDue(long now) { return seen && due <= now; }
        boolean learned() { return seen && reps >= 2; }
    }

    private Srs() {}

    static List<Card> parse(String json, String lessonId) {
        List<Card> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Card c = new Card();
                c.front = o.optString("front").trim();
                c.back = o.optString("back").trim();
                c.star = o.optBoolean("star");
                c.seen = o.optBoolean("seen");
                c.ease = o.optDouble("ease", 2.5);
                c.interval = o.optInt("interval");
                c.reps = o.optInt("reps");
                c.lapses = o.optInt("lapses");
                c.due = o.optLong("due");
                c.lessonId = lessonId;
                if (!c.front.isEmpty() && !c.back.isEmpty()) out.add(c);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static String toJson(List<Card> cards) {
        JSONArray arr = new JSONArray();
        try {
            for (Card c : cards) {
                arr.put(new JSONObject().put("front", c.front).put("back", c.back).put("star", c.star).put("seen", c.seen)
                        .put("ease", c.ease).put("interval", c.interval).put("reps", c.reps).put("lapses", c.lapses).put("due", c.due));
            }
        } catch (Exception ignored) {
        }
        return arr.toString();
    }

    /** The interval in days a rating would give, without changing the card. */
    static long nextDueIn(Card c, int grade) {
        Card copy = new Card();
        copy.ease = c.ease;
        copy.interval = c.interval;
        copy.reps = c.reps;
        rate(copy, grade, 0);
        return copy.due;
    }

    static void rate(Card c, int grade, long now) {
        c.seen = true;
        if (grade == AGAIN) {
            c.lapses++;
            c.reps = 0;
            c.ease = Math.max(1.3, c.ease - 0.2);
            c.interval = 0;
            c.due = now + 10 * MINUTE;
            return;
        }
        double days;
        if (c.reps == 0) days = grade == EASY ? 3 : 1;
        else if (c.reps == 1) days = grade == HARD ? 2 : grade == GOOD ? 3 : 5;
        else days = c.interval * (grade == HARD ? 1.2 : grade == GOOD ? c.ease : c.ease * 1.3);
        if (grade == HARD) c.ease = Math.max(1.3, c.ease - 0.15);
        if (grade == EASY) c.ease += 0.15;
        c.interval = (int) Math.max(1, Math.round(days));
        c.reps++;
        c.due = now + c.interval * DAY;
    }

    static String label(long ms) {
        if (ms < 60 * MINUTE) return Math.max(1, ms / MINUTE) + "m";
        if (ms < DAY) return ms / (60 * MINUTE) + "h";
        long d = Math.round(ms / (double) DAY);
        if (d < 30) return d + "d";
        if (d < 365) return Math.round(d / 30.0) + "mo";
        return Math.round(d / 365.0) + "y";
    }
}
