package com.lessonnotes.app;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Transcribes audio that was saved but not yet transcribed: audio recovered after a crash, or
 * the rest of a lesson the student chose to finish later. Pieces are always the end of the
 * lesson, so their text is appended in order. When done, notes are written if a Claude key is set.
 */
final class PendingJob {
    private static final Map<String, String> progress = new HashMap<>();
    private static final Map<String, String> errors = new HashMap<>();
    private static Runnable listener;

    private PendingJob() {}

    static void setListener(Runnable r) { listener = r; }
    static void clearListener(Runnable r) { if (listener == r) listener = null; }
    static boolean isRunning(String id) { return progress.containsKey(id); }
    static String progress(String id) { return progress.get(id); }
    static String error(String id) { return errors.get(id); }

    private static void fire() {
        if (listener != null) listener.run();
    }

    /** Call from the main thread. Does nothing if the lesson has no saved audio or a job is already running. */
    static void start(Context context, String id) {
        if (isRunning(id)) return;
        Context app = context.getApplicationContext();
        File dir = Store.pendingDir(app, id);
        if (Chunks.list(dir).isEmpty()) {
            Store.update(app, id, l -> l.pendingSec = 0);
            return;
        }
        errors.remove(id);
        String engine = Transcriber.availableEngine(app);
        if (engine == null) {
            errors.put(id, "To transcribe this audio, download the on-phone Whisper model or add a Groq key in Settings.");
            fire();
            return;
        }
        progress.put(id, "Transcribing saved audio…");
        fire();
        Bg.run(() -> {
            String error = null;
            try (Transcriber t = Transcriber.open(app, engine)) {
                List<Chunks.Chunk> chunks = Chunks.list(dir);
                int total = 0;
                for (Chunks.Chunk c : chunks) total += c.seconds;
                int done = 0;
                for (Chunks.Chunk c : chunks) {
                    Store.Lesson l = Store.load(app, id);
                    if (l == null) return;
                    String text = Chunks.clean(t.transcribe(c.pcm, Chunks.prompt(l.subject, l.transcript)), c.voiced);
                    StringBuilder add = new StringBuilder();
                    if (!text.isEmpty()) add.append(Chunks.stamp(c.startSec)).append(' ').append(text);
                    for (int i = 0; i < c.marks; i++) add.append(add.length() > 0 ? " " : "").append(LiveTranscribeService.MARK);
                    int seconds = c.seconds;
                    Store.update(app, id, x -> {
                        if (add.length() > 0) x.transcript = x.transcript.isEmpty() ? add.toString() : x.transcript.trim() + "\n\n" + add;
                        x.pendingSec = Math.max(0, x.pendingSec - seconds);
                    });
                    Chunks.delete(c);
                    done += c.seconds;
                    String msg = "Transcribing saved audio… " + (100 * done / Math.max(1, total)) + "%";
                    Bg.ui(() -> {
                        if (progress.containsKey(id)) progress.put(id, msg);
                        fire();
                    });
                }
                dir.delete();
                Store.update(app, id, x -> x.pendingSec = 0);
            } catch (GroqClient.RateLimited e) {
                error = "Groq's free limit was reached. Try again in a while; nothing was lost.";
            } catch (IOException e) {
                error = Ui.errorText(e) + " The audio is still saved; try again later.";
            } catch (Exception e) {
                error = Ui.errorText(e);
            }
            String err = error;
            Bg.ui(() -> {
                progress.remove(id);
                if (err != null) {
                    errors.put(id, err);
                } else {
                    Store.Lesson l = Store.load(app, id);
                    if (l != null && l.notes.isEmpty() && Prefs.hasApiKey(app)) NotesJob.start(app, id, Prefs.style(app));
                }
                fire();
            });
        });
    }
}
