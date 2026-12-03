package com.lessonnotes.app;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Saved pieces of audio waiting to be transcribed, and the text helpers shared by every engine. */
final class Chunks {
    static final class Chunk {
        File pcm;
        int seq;
        /** Where this piece starts in the lesson, in seconds of recording. */
        int startSec;
        int seconds;
        int marks;
        float voiced;
    }

    private static final Pattern TIMESTAMP = Pattern.compile("\\[\\d{1,2}:\\d{2}(?::\\d{2})?\\]\\s*");

    private static final Set<String> HALLUCINATIONS = new HashSet<>(Arrays.asList(
            "thankyou", "thanks", "thanksforwatching", "thankyouforwatching", "you", "bye", "byebye", "thankyousomuch",
            "thankyouverymuch", "pleasesubscribe", "subtitlesbytheamaraorgcommunity", "okay", "ok", "music", "applause",
            "silence", "blankaudio"));

    private Chunks() {}

    static String name(int seq) { return String.format(Locale.US, "%05d", seq); }

    /** Saves a piece's details next to its audio so it can be recovered after a crash. */
    static void writeMeta(Chunk c) {
        try {
            JSONObject o = new JSONObject().put("seq", c.seq).put("startSec", c.startSec).put("seconds", c.seconds)
                    .put("marks", c.marks).put("voiced", c.voiced);
            Files.write(new File(c.pcm.getParentFile(), name(c.seq) + ".json").toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    static void delete(Chunk c) {
        c.pcm.delete();
        new File(c.pcm.getParentFile(), name(c.seq) + ".json").delete();
    }

    /** Pieces saved in a folder, oldest first. */
    static List<Chunk> list(File dir) {
        List<Chunk> out = new ArrayList<>();
        File[] files = dir.listFiles((d, n) -> n.matches("\\d{5}\\.pcm"));
        if (files == null) return out;
        Arrays.sort(files);
        for (File f : files) {
            Chunk c = new Chunk();
            c.pcm = f;
            c.seq = Integer.parseInt(f.getName().substring(0, 5));
            c.seconds = Math.round(f.length() / (2f * AudioCodec.RATE));
            c.voiced = 1;
            try {
                JSONObject o = new JSONObject(new String(Files.readAllBytes(new File(dir, name(c.seq) + ".json").toPath()), StandardCharsets.UTF_8));
                c.startSec = o.optInt("startSec");
                c.marks = o.optInt("marks");
                c.voiced = (float) o.optDouble("voiced", 1);
            } catch (Exception ignored) {
            }
            out.add(c);
        }
        return out;
    }

    static int totalSeconds(File dir) {
        int s = 0;
        for (Chunk c : list(dir)) s += c.seconds;
        return s;
    }

    static String clock(int sec) {
        return sec >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60)
                : String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
    }

    /** "[12:30]" timestamp that starts each paragraph of a transcript. */
    static String stamp(int sec) { return "[" + clock(sec) + "]"; }

    static String stripTimestamps(String s) { return TIMESTAMP.matcher(s).replaceAll(""); }

    static Pattern timestampPattern() { return TIMESTAMP; }

    /** Removes Whisper's well-known inventions on near-silent audio ("Thank you for watching"). */
    static String clean(String text, float voiced) {
        String t = text == null ? "" : text.trim();
        String norm = t.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        if (norm.isEmpty() || (HALLUCINATIONS.contains(norm) && voiced < 0.5f)) return "";
        return t;
    }

    /** Text given to Whisper so it continues the lesson's wording and spelling. */
    static String prompt(String subject, String recentText) {
        String tail = stripTimestamps(recentText).replace(LiveTranscribeService.MARK, "").trim();
        if (tail.length() > 350) {
            int sp = tail.indexOf(' ', tail.length() - 350);
            tail = tail.substring(sp < 0 ? tail.length() - 350 : sp + 1);
        }
        String lead = subject == null || subject.isEmpty() ? "" : subject + " lesson. ";
        return (lead + tail).trim();
    }
}
