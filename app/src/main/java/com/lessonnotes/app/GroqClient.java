package com.lessonnotes.app;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Sends audio to Groq's free Whisper large-v3 transcription API. */
final class GroqClient {
    /** The key was rejected; retrying with the same key won't help. */
    static final class AuthException extends IOException {
        AuthException(String m) { super(m); }
    }

    /** Over the free-tier limit; try again after waitMs. */
    static final class RateLimited extends IOException {
        final long waitMs;
        RateLimited(long waitMs) {
            super("Groq's free limit was reached for now.");
            this.waitMs = waitMs;
        }
    }

    /** Groq refused this piece of audio; retrying it won't help. */
    static final class Rejected extends IOException {
        Rejected(String m) { super(m); }
    }

    private GroqClient() {}

    static String transcribe(String key, File audio, String mime, String language, String prompt) throws IOException {
        String boundary = "LessonNotes" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        field(body, boundary, "model", "whisper-large-v3");
        field(body, boundary, "response_format", "json");
        field(body, boundary, "temperature", "0");
        if (!language.isEmpty()) field(body, boundary, "language", language);
        if (!prompt.isEmpty()) field(body, boundary, "prompt", prompt);
        String ext = mime.contains("wav") ? "wav" : "m4a";
        write(body, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"part." + ext
                + "\"\r\nContent-Type: " + mime + "\r\n\r\n");
        body.write(Files.readAllBytes(audio.toPath()));
        write(body, "\r\n--" + boundary + "--\r\n");

        HttpURLConnection conn = (HttpURLConnection) new URL("https://api.groq.com/openai/v1/audio/transcriptions").openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(20_000);
            conn.setReadTimeout(90_000);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.size());
            conn.setRequestProperty("Authorization", "Bearer " + key);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            try (OutputStream out = conn.getOutputStream()) {
                body.writeTo(out);
            }
            int code = conn.getResponseCode();
            String text = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code == 401 || code == 403) throw new AuthException("Groq rejected the key. Check it in Settings.");
            if (code == 429) {
                long wait = 20_000;
                try {
                    String ra = conn.getHeaderField("retry-after");
                    if (ra != null) wait = Math.max(2_000, (long) (Double.parseDouble(ra.trim()) * 1000));
                } catch (NumberFormatException ignored) {
                }
                throw new RateLimited(Math.min(wait, 10 * 60_000));
            }
            if (code >= 500) throw new IOException("Groq is having problems (" + code + ").");
            if (code >= 400) {
                String detail = "";
                try {
                    detail = new JSONObject(text).getJSONObject("error").optString("message");
                } catch (Exception ignored) {
                }
                throw new Rejected("Groq could not transcribe part of the audio" + (detail.isEmpty() ? "." : ": " + detail));
            }
            try {
                return new JSONObject(text).optString("text").trim();
            } catch (Exception e) {
                throw new IOException("Could not read Groq's reply.");
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void field(ByteArrayOutputStream out, String boundary, String name, String value) throws IOException {
        write(out, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n");
    }

    private static void write(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }
}
