package com.lessonnotes.app;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Lessons are kept as one JSON file each in the app's private storage. */
final class Store {
    static final class Lesson {
        String id;
        String title = "";
        long createdAt;
        int durationSec;
        String transcript = "";
        String notes = "";
        /** Cloud mode: path of the recording until it has been transcribed, and the server's job ID. */
        String audioPath = "";
        String jobId = "";

        String meta() {
            String when = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(createdAt));
            if (durationSec <= 0) return when;
            int min = Math.max(1, Math.round(durationSec / 60f));
            return when + "  ·  " + min + " min";
        }
    }

    private Store() {}

    private static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "lessons");
        d.mkdirs();
        return d;
    }

    static Lesson create(Context c, String transcript, int durationSec) {
        return create(c, transcript, "", durationSec);
    }

    static Lesson create(Context c, String transcript, String audioPath, int durationSec) {
        Lesson l = new Lesson();
        l.audioPath = audioPath;
        l.createdAt = System.currentTimeMillis();
        l.id = Long.toString(l.createdAt);
        l.title = "Lesson, " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(l.createdAt));
        l.transcript = transcript;
        l.durationSec = durationSec;
        save(c, l);
        return l;
    }

    static synchronized void save(Context c, Lesson l) {
        try {
            JSONObject o = new JSONObject();
            o.put("id", l.id);
            o.put("title", l.title);
            o.put("createdAt", l.createdAt);
            o.put("durationSec", l.durationSec);
            o.put("transcript", l.transcript);
            o.put("notes", l.notes);
            o.put("audioPath", l.audioPath);
            o.put("jobId", l.jobId);
            File tmp = new File(dir(c), l.id + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(new File(dir(c), l.id + ".json"))) throw new java.io.IOException("rename failed");
        } catch (Exception e) {
            throw new RuntimeException("Could not save the lesson", e);
        }
    }

    static synchronized Lesson load(Context c, String id) {
        return read(new File(dir(c), id + ".json"));
    }

    static synchronized List<Lesson> all(Context c) {
        List<Lesson> out = new ArrayList<>();
        File[] files = dir(c).listFiles((d, name) -> name.endsWith(".json"));
        if (files != null) {
            for (File f : files) {
                Lesson l = read(f);
                if (l != null) out.add(l);
            }
        }
        out.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
        return out;
    }

    static synchronized void delete(Context c, String id) {
        Lesson l = load(c, id);
        if (l != null && !l.audioPath.isEmpty()) new File(l.audioPath).delete();
        new File(dir(c), id + ".json").delete();
    }

    private static Lesson read(File f) {
        try {
            JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            Lesson l = new Lesson();
            l.id = o.getString("id");
            l.title = o.optString("title");
            l.createdAt = o.optLong("createdAt");
            l.durationSec = o.optInt("durationSec");
            l.transcript = o.optString("transcript");
            l.notes = o.optString("notes");
            l.audioPath = o.optString("audioPath");
            l.jobId = o.optString("jobId");
            return l;
        } catch (Exception e) {
            return null;
        }
    }
}
