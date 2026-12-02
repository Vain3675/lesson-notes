package com.lessonnotes.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Runs note generation off the main thread and survives screen rotation. */
final class NotesJob {
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<String> running = new HashSet<>();
    private static final Map<String, String> errors = new HashMap<>();
    private static Runnable listener;

    private NotesJob() {}

    static void setListener(Runnable r) { listener = r; }
    static boolean isRunning(String id) { return running.contains(id); }
    static String error(String id) { return errors.get(id); }

    /** Call from the main thread. */
    static void start(Context context, String id, int style) {
        if (running.contains(id)) return;
        Context app = context.getApplicationContext();
        errors.remove(id);
        String key = Prefs.apiKey(app);
        if (key.isEmpty()) {
            errors.put(id, "Add your Claude API key in Settings, then try again.");
            return;
        }
        Store.Lesson lesson = Store.load(app, id);
        if (lesson == null) return;
        if (lesson.transcript.trim().isEmpty()) {
            errors.put(id, "The transcript is empty, so there is nothing to make notes from.");
            return;
        }
        String model = Prefs.model(app);
        String transcript = lesson.transcript;
        running.add(id);
        EXEC.execute(() -> {
            String error = null;
            try {
                String reply = ClaudeClient.generate(key, model, style, transcript).trim();
                Store.Lesson l = Store.load(app, id);
                if (l != null) {
                    if (reply.regionMatches(true, 0, "TITLE:", 0, 6)) {
                        int nl = reply.indexOf('\n');
                        String title = (nl < 0 ? reply.substring(6) : reply.substring(6, nl)).replace("*", "").replace("#", "").trim();
                        reply = nl < 0 ? "" : reply.substring(nl + 1).trim();
                        if (!title.isEmpty()) l.title = title;
                    }
                    l.notes = reply;
                    Store.save(app, l);
                }
            } catch (java.net.UnknownHostException | java.net.ConnectException e) {
                error = "No internet connection. The transcript is saved; try again when you are online.";
            } catch (java.net.SocketTimeoutException e) {
                error = "The request timed out. The transcript is saved; try again.";
            } catch (Exception e) {
                error = e.getMessage() == null ? "Something went wrong. Try again." : e.getMessage();
            }
            String err = error;
            MAIN.post(() -> {
                running.remove(id);
                if (err != null) errors.put(id, err);
                if (listener != null) listener.run();
            });
        });
    }
}
