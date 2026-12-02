package com.lessonnotes.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Turns a lesson into notes off the main thread and survives screen rotation.
 * Cloud mode: upload the recording, wait for the transcript, then ask the server for notes.
 * Own-key mode: send the on-device transcript straight to Claude.
 * Each step is saved as it completes, so a retry continues where it stopped.
 */
final class NotesJob {
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, String> stages = new HashMap<>();
    private static final Map<String, String> errors = new HashMap<>();
    private static Runnable listener;

    private NotesJob() {}

    static void setListener(Runnable r) { listener = r; }
    static boolean isRunning(String id) { return stages.containsKey(id); }
    /** What the job is doing right now, for display. */
    static String stage(String id) { return stages.get(id); }
    static String error(String id) { return errors.get(id); }

    /** Call from the main thread. */
    static void start(Context context, String id, int style) {
        if (isRunning(id)) return;
        Context app = context.getApplicationContext();
        errors.remove(id);
        Store.Lesson lesson = Store.load(app, id);
        if (lesson == null) return;
        boolean cloud = Prefs.cloud(app);
        boolean hasAudio = !lesson.audioPath.isEmpty() || !lesson.jobId.isEmpty();
        if (!Prefs.ready(app)) {
            errors.put(id, "Add a server address or your own Claude API key in Settings, then try again.");
            return;
        }
        if (lesson.transcript.trim().isEmpty() && !(cloud && hasAudio)) {
            errors.put(id, hasAudio
                    ? "This lesson is an audio recording, which needs the Lesson Notes server. Remove your own API key in Settings, then try again."
                    : "The transcript is empty, so there is nothing to make notes from.");
            return;
        }
        stages.put(id, "Starting…");
        EXEC.execute(() -> {
            String error = null;
            try {
                if (cloud) runCloud(app, id, style);
                else runOwnKey(app, id, style);
            } catch (java.net.UnknownHostException | java.net.ConnectException e) {
                error = "No internet connection. Your lesson is saved; try again when you are online.";
            } catch (java.net.SocketTimeoutException e) {
                error = "The request timed out. Your lesson is saved; try again.";
            } catch (Exception e) {
                error = e.getMessage() == null ? "Something went wrong. Try again." : e.getMessage();
            }
            String err = error;
            MAIN.post(() -> {
                stages.remove(id);
                if (err != null) errors.put(id, err);
                if (listener != null) listener.run();
            });
        });
    }

    private static void stage(String id, String text) {
        MAIN.post(() -> {
            if (stages.containsKey(id)) stages.put(id, text);
            if (listener != null) listener.run();
        });
    }

    private static void runCloud(Context app, String id, int style) throws Exception {
        CloudClient api = new CloudClient(app);
        Store.Lesson l = Store.load(app, id);
        if (l == null) return;

        if (l.transcript.trim().isEmpty()) {
            String text = null;
            // A job that the server no longer knows is uploaded once more.
            for (int attempt = 0; attempt < 2 && text == null; attempt++) {
                if (l.jobId.isEmpty()) {
                    File audio = new File(l.audioPath);
                    if (l.audioPath.isEmpty() || !audio.exists() || audio.length() == 0) {
                        throw new Exception("The recording for this lesson is missing or empty, so it cannot be transcribed.");
                    }
                    stage(id, "Uploading the recording…");
                    String job = api.upload(audio, l.durationSec, Prefs.language(app));
                    l = Store.load(app, id);
                    if (l == null) return;
                    l.jobId = job;
                    Store.save(app, l);
                }
                stage(id, "Transcribing the lesson…\nThis usually takes a minute or two.");
                try {
                    text = waitForTranscript(api, l.jobId);
                } catch (CloudClient.JobFailed e) {
                    l = Store.load(app, id);
                    if (l == null) return;
                    l.jobId = "";
                    Store.save(app, l);
                    if (attempt == 1 || l.audioPath.isEmpty()) throw e;
                }
            }
            l = Store.load(app, id);
            if (l == null) return;
            if (text == null || text.trim().isEmpty()) {
                throw new Exception("No speech was found in the recording. Try recording closer to the speaker.");
            }
            l.transcript = text.trim();
            l.jobId = "";
            if (!l.audioPath.isEmpty()) new File(l.audioPath).delete();
            l.audioPath = "";
            Store.save(app, l);
        }

        stage(id, "Writing your notes…");
        saveNotes(app, id, api.notes(l.transcript, style));
    }

    private static String waitForTranscript(CloudClient api, String job) throws Exception {
        long deadline = System.currentTimeMillis() + 30 * 60_000L;
        while (System.currentTimeMillis() < deadline) {
            String text = api.transcript(job);
            if (text != null) return text;
            Thread.sleep(4000);
        }
        throw new Exception("Transcription is taking longer than expected. Try again in a few minutes; the upload does not need repeating.");
    }

    private static void runOwnKey(Context app, String id, int style) throws Exception {
        Store.Lesson l = Store.load(app, id);
        if (l == null) return;
        String key = Prefs.apiKey(app);
        if (key.isEmpty()) throw new Exception("Your API key could not be read. Enter it again in Settings.");
        stage(id, "Claude is writing your notes…\nLong lessons can take a minute or two.");
        saveNotes(app, id, ClaudeClient.generate(key, Prefs.model(app), style, l.transcript));
    }

    private static void saveNotes(Context app, String id, String reply) {
        reply = reply.trim();
        Store.Lesson l = Store.load(app, id);
        if (l == null) return;
        if (reply.regionMatches(true, 0, "TITLE:", 0, 6)) {
            int nl = reply.indexOf('\n');
            String title = (nl < 0 ? reply.substring(6) : reply.substring(6, nl)).replace("*", "").replace("#", "").trim();
            reply = nl < 0 ? "" : reply.substring(nl + 1).trim();
            if (!title.isEmpty()) l.title = title;
        }
        l.notes = reply;
        Store.save(app, l);
    }
}
