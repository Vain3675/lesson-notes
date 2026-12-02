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
 * The recording in progress, saved every few seconds. If the app or phone dies mid-lesson,
 * the next launch turns the draft into a lesson so nothing is lost.
 */
final class Draft {
    private Draft() {}

    private static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "draft.json");
    }

    static synchronized void save(Context c, String transcript, long elapsedMs, long startedAt, String subject, double cost) {
        try {
            JSONObject o = new JSONObject();
            o.put("transcript", transcript);
            o.put("elapsedMs", elapsedMs);
            o.put("startedAt", startedAt);
            o.put("subject", subject);
            o.put("cost", cost);
            File tmp = new File(c.getApplicationContext().getFilesDir(), "draft.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(o.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            tmp.renameTo(file(c));
        } catch (Exception ignored) {
        }
    }

    static synchronized void delete(Context c) {
        file(c).delete();
    }

    /** Turns a recording left behind by a crash into a lesson. Returns its ID, or null if there was none. */
    static synchronized String recover(Context c) {
        if (LiveTranscribeService.isRunning()) return null;
        File f = file(c);
        if (!f.exists()) return null;
        try {
            JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            String text = o.optString("transcript").trim();
            if (text.replace(LiveTranscribeService.MARK, "").trim().isEmpty()) return null;
            long startedAt = o.optLong("startedAt", System.currentTimeMillis());
            String title = "Recovered lesson, " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(startedAt));
            Store.Lesson l = Store.create(c, title, text, (int) (o.optLong("elapsedMs") / 1000), o.optString("subject"), "lesson");
            double cost = o.optDouble("cost", 0);
            Store.addCost(c, l.id, cost);
            return l.id;
        } catch (Exception e) {
            return null;
        } finally {
            f.delete();
        }
    }
}
