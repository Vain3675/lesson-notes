package com.lessonnotes.app;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.Date;

/**
 * The recording in progress lives in one folder: session.json (transcript so far, timing, subject)
 * plus any audio pieces not yet transcribed. If the app or phone dies mid-lesson, the next launch
 * turns it into a lesson; saved audio is moved to the lesson and transcribed. Audio that was never
 * saved (the phone's built-in recognition keeps none) can't be recovered.
 */
final class Draft {
    private Draft() {}

    static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "session");
        d.mkdirs();
        return d;
    }

    private static File file(Context c) { return new File(dir(c), "session.json"); }

    static synchronized void save(Context c, String transcript, long elapsedMs, long startedAt, String subject, double cost, int marks) {
        try {
            JSONObject o = new JSONObject();
            o.put("transcript", transcript);
            o.put("elapsedMs", elapsedMs);
            o.put("startedAt", startedAt);
            o.put("subject", subject);
            o.put("cost", cost);
            o.put("marks", marks);
            File tmp = new File(dir(c), "session.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(o.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            tmp.renameTo(file(c));
        } catch (Exception ignored) {
        }
    }

    /** Deletes the session folder and everything in it. */
    static synchronized void delete(Context c) {
        File[] files = dir(c).listFiles();
        if (files != null) for (File f : files) f.delete();
    }

    /** Moves a session's untranscribed audio into a lesson's pending folder. Returns the seconds moved. */
    static int moveAudio(Context c, String lessonId) {
        File from = dir(c);
        File to = Store.pendingDir(c, lessonId);
        to.mkdirs();
        int seconds = 0;
        for (Chunks.Chunk ch : Chunks.list(from)) {
            String n = Chunks.name(ch.seq);
            new File(from, n + ".json").renameTo(new File(to, n + ".json"));
            if (ch.pcm.renameTo(new File(to, n + ".pcm"))) seconds += ch.seconds;
        }
        return seconds;
    }

    /** Turns a recording left behind by a crash into a lesson. Returns its ID, or null if there was none. */
    static synchronized String recover(Context c) {
        if (LiveTranscribeService.isRunning()) return null;
        File f = file(c);
        // Audio still being captured when the app died: keep it as the last piece if it's long enough.
        LiveTranscribeService.salvageLiveAudio(c);
        boolean hasAudio = !Chunks.list(dir(c)).isEmpty();
        if (!f.exists() && !hasAudio) {
            delete(c);
            return null;
        }
        try {
            JSONObject o = f.exists()
                    ? new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8))
                    : new JSONObject();
            StringBuilder text = new StringBuilder(o.optString("transcript").trim());
            for (int i = o.optInt("marks"); i > 0; i--) text.append(' ').append(LiveTranscribeService.MARK);
            if (text.toString().replace(LiveTranscribeService.MARK, "").trim().isEmpty() && !hasAudio) return null;
            long startedAt = o.optLong("startedAt", System.currentTimeMillis());
            String title = "Recovered lesson, " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(startedAt));
            Store.Lesson l = Store.create(c, title, text.toString().trim(), (int) (o.optLong("elapsedMs") / 1000), o.optString("subject"), "lesson");
            int seconds = moveAudio(c, l.id);
            double cost = o.optDouble("cost", 0);
            Store.update(c, l.id, x -> {
                x.pendingSec = seconds;
                x.costUsd += cost;
            });
            if (seconds > 0) PendingJob.start(c, l.id);
            return l.id;
        } catch (Exception e) {
            return null;
        } finally {
            delete(c);
        }
    }
}
