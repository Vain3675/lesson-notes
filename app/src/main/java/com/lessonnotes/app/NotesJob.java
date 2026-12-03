package com.lessonnotes.app;

import android.content.Context;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.Map;

/** Writes a lesson's notes in the background, streaming them in as Claude writes. Survives screen rotation. */
final class NotesJob {
    private static final Map<String, String> stages = new HashMap<>();
    private static final Map<String, String> partials = new HashMap<>();
    private static final Map<String, String> errors = new HashMap<>();
    private static Runnable listener;

    private NotesJob() {}

    static void setListener(Runnable r) { listener = r; }
    static void clearListener(Runnable r) { if (listener == r) listener = null; }
    static boolean isRunning(String id) { return stages.containsKey(id); }
    static String stage(String id) { return stages.get(id); }
    static String error(String id) { return errors.get(id); }
    /** The notes written so far while the job runs. */
    static String partial(String id) {
        String p = partials.get(id);
        return p == null ? "" : p;
    }

    private static void fire() {
        if (listener != null) listener.run();
    }

    /** Call from the main thread. */
    static void start(Context context, String id, int style) {
        if (isRunning(id)) return;
        Context app = context.getApplicationContext();
        errors.remove(id);
        partials.remove(id);
        String key = Prefs.apiKey(app);
        Store.Lesson l = Store.load(app, id);
        if (l == null) return;
        if (key.isEmpty()) {
            errors.put(id, "Add your Claude API key in Settings, then try again.");
            fire();
            return;
        }
        if (l.transcript.trim().replace(LiveTranscribeService.MARK, "").trim().isEmpty()) {
            errors.put(id, "The transcript is empty, so there is nothing to make notes from.");
            fire();
            return;
        }
        String model = Prefs.model(app);
        String instructions = Prefs.instructions(app, l.subject);
        String system = l.isReview() ? Prompts.review(instructions)
                : "combined".equals(l.kind) ? Prompts.combine(instructions)
                : Prompts.notes(style, instructions);
        String user = l.isMulti()
                ? "Here are the lessons:\n\n" + l.transcript
                : "Here is the lesson transcript:\n\n<transcript>\n" + l.transcript + "\n</transcript>";
        stages.put(id, l.isReview() ? "Claude is building your exam review…"
                : l.isMulti() ? "Claude is combining your notes…" : "Claude is writing your notes…");
        fire();

        Bg.run(() -> {
            String error = null;
            try {
                long[] last = {0};
                ClaudeClient.Result r = ClaudeClient.send(key, model,
                        ClaudeClient.request(model, l.isMulti() ? 16000 : Prompts.maxTokens(style), system, ClaudeClient.userMessage(user)),
                        soFar -> {
                            long now = SystemClock.uptimeMillis();
                            if (now - last[0] < 250) return;
                            last[0] = now;
                            String shown = stripTitle(soFar);
                            Bg.ui(() -> {
                                if (stages.containsKey(id)) {
                                    partials.put(id, shown);
                                    fire();
                                }
                            });
                        });
                save(app, id, r);
            } catch (Exception e) {
                error = Ui.errorText(e);
            }
            String err = error;
            Bg.ui(() -> {
                stages.remove(id);
                partials.remove(id);
                if (err != null) errors.put(id, err);
                fire();
            });
        });
    }

    private static String stripTitle(String s) {
        String t = s.trim();
        if (!t.regionMatches(true, 0, "TITLE:", 0, 6)) return t;
        int nl = t.indexOf('\n');
        return nl < 0 ? "" : t.substring(nl + 1).trim();
    }

    private static void save(Context app, String id, ClaudeClient.Result r) {
        String reply = r.text.trim();
        String title = null;
        if (reply.regionMatches(true, 0, "TITLE:", 0, 6)) {
            int nl = reply.indexOf('\n');
            title = (nl < 0 ? reply.substring(6) : reply.substring(6, nl)).replace("*", "").replace("#", "").trim();
            reply = nl < 0 ? "" : reply.substring(nl + 1).trim();
        }
        if (r.truncated()) reply += "\n\n*These notes were cut off because they reached the length limit. Try the short summary or outline style.*";
        String notes = reply;
        String newTitle = title;
        Store.update(app, id, l -> {
            l.notes = notes;
            if (newTitle != null && !newTitle.isEmpty()) l.title = newTitle;
            l.costUsd += r.cost;
        });
    }
}
