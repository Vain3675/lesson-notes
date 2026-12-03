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
        /** For a recorded or imported lesson, its transcript. For an exam review, the combined source material. */
        String transcript = "";
        String notes = "";
        String subject = "";
        /** "lesson", "import", "combined" (merged notes) or "review" (exam review). */
        String kind = "lesson";
        double costUsd;
        /** Saved quiz, flashcards and Ask chat, each as a JSON array string. */
        String quiz = "";
        String cards = "";
        String chat = "";
        int quizBest = -1;
        /** Past quiz results, JSON array of {t, score, total, mode}. */
        String quizHistory = "";
        /** Seconds of saved audio still waiting to be transcribed (see PendingJob). */
        int pendingSec;
        boolean pinned;
        boolean favorite;
        /** Tags as a JSON array string. */
        String tags = "";

        java.util.List<String> tagList() {
            java.util.List<String> out = new ArrayList<>();
            try {
                org.json.JSONArray a = new org.json.JSONArray(tags.isEmpty() ? "[]" : tags);
                for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
            } catch (Exception ignored) {
            }
            return out;
        }

        void setTags(java.util.List<String> list) {
            tags = list.isEmpty() ? "" : new org.json.JSONArray(list).toString();
        }

        boolean isReview() { return "review".equals(kind); }
        /** Built from several lessons rather than one recording. */
        boolean isMulti() { return isReview() || "combined".equals(kind); }

        String date() {
            return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(createdAt));
        }

        /** Date, length and cost, without the subject (shown separately in the list). */
        String shortMeta() {
            StringBuilder sb = new StringBuilder();
            if (isReview()) sb.append("Exam review  ·  ");
            else if ("combined".equals(kind)) sb.append("Combined  ·  ");
            sb.append(DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(createdAt)));
            if (durationSec > 0) sb.append("  ·  ").append(Math.max(1, Math.round(durationSec / 60f))).append(" min");
            if (costUsd > 0) sb.append("  ·  ").append(Ui.money(costUsd));
            for (String t : tagList()) sb.append("  #").append(t);
            return sb.toString();
        }

        /** A line or two of plain text to preview the lesson in the list. */
        String preview() {
            String src = notes.isEmpty() ? (isMulti() ? "" : transcript) : notes;
            StringBuilder sb = new StringBuilder();
            for (String raw : src.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("---")) continue;
                line = Chunks.stripTimestamps(line).replaceAll("^[-*•>]\\s+|^\\d+[.)]\\s+", "").replace("**", "").replace("==", "")
                        .replace(LiveTranscribeService.MARK, "★").trim();
                if (line.isEmpty()) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(line);
                if (sb.length() > 220) break;
            }
            return sb.toString();
        }

        String meta() {
            StringBuilder sb = new StringBuilder();
            if (!subject.isEmpty()) sb.append(subject).append("  ·  ");
            if (isReview()) sb.append("Exam review  ·  ");
            else if ("combined".equals(kind)) sb.append("Combined notes  ·  ");
            sb.append(date());
            if (durationSec > 0) sb.append("  ·  ").append(Math.max(1, Math.round(durationSec / 60f))).append(" min");
            if (costUsd > 0) sb.append("  ·  ").append(Ui.money(costUsd));
            return sb.toString();
        }
    }

    interface Edit { void apply(Lesson l); }

    private Store() {}

    private static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "lessons");
        d.mkdirs();
        return d;
    }

    static Lesson create(Context c, String transcript, int durationSec) {
        return create(c, null, transcript, durationSec, "", "lesson");
    }

    static synchronized Lesson create(Context c, String title, String transcript, int durationSec, String subject, String kind) {
        Lesson l = new Lesson();
        l.createdAt = System.currentTimeMillis();
        l.id = Long.toString(l.createdAt);
        while (new File(dir(c), l.id + ".json").exists()) l.id = Long.toString(Long.parseLong(l.id) + 1);
        l.title = title != null ? title : "Lesson, " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(l.createdAt));
        l.transcript = transcript;
        l.durationSec = durationSec;
        l.subject = subject == null ? "" : subject;
        l.kind = kind;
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
            o.put("subject", l.subject);
            o.put("kind", l.kind);
            o.put("costUsd", l.costUsd);
            o.put("quiz", l.quiz);
            o.put("cards", l.cards);
            o.put("chat", l.chat);
            o.put("quizBest", l.quizBest);
            o.put("quizHistory", l.quizHistory);
            o.put("pendingSec", l.pendingSec);
            o.put("pinned", l.pinned);
            o.put("favorite", l.favorite);
            o.put("tags", l.tags);
            File tmp = new File(dir(c), l.id + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(o.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!tmp.renameTo(new File(dir(c), l.id + ".json"))) throw new java.io.IOException("rename failed");
        } catch (Exception e) {
            throw new RuntimeException("Could not save the lesson", e);
        }
    }

    /** Loads, changes and saves a lesson in one step. Returns the updated lesson, or null if it no longer exists. */
    static synchronized Lesson update(Context c, String id, Edit edit) {
        Lesson l = load(c, id);
        if (l == null) return null;
        edit.apply(l);
        save(c, l);
        return l;
    }

    static void addCost(Context c, String id, double usd) {
        if (usd > 0) update(c, id, l -> l.costUsd += usd);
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
        out.sort((a, b) -> a.pinned != b.pinned ? (a.pinned ? -1 : 1) : Long.compare(b.createdAt, a.createdAt));
        return out;
    }

    static synchronized void delete(Context c, String id) {
        new File(dir(c), id + ".json").delete();
        File pending = pendingDir(c, id);
        File[] files = pending.listFiles();
        if (files != null) for (File f : files) f.delete();
        pending.delete();
    }

    /** Folder holding a lesson's saved audio that still needs transcribing. */
    static File pendingDir(Context c, String id) {
        return new File(new File(c.getApplicationContext().getFilesDir(), "pending"), id);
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
            l.subject = o.optString("subject");
            l.kind = o.optString("kind", "lesson");
            l.costUsd = o.optDouble("costUsd", 0);
            l.quiz = o.optString("quiz");
            l.cards = o.optString("cards");
            l.chat = o.optString("chat");
            l.quizBest = o.optInt("quizBest", -1);
            l.quizHistory = o.optString("quizHistory");
            l.pendingSec = o.optInt("pendingSec");
            l.pinned = o.optBoolean("pinned");
            l.favorite = o.optBoolean("favorite");
            l.tags = o.optString("tags");
            return l;
        } catch (Exception e) {
            return null;
        }
    }
}
