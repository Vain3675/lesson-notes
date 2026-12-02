package com.lessonnotes.app;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Talks to the Lesson Notes server, which holds the transcription and Claude keys. */
final class CloudClient {
    private final String base;
    private final String device;

    CloudClient(Context c) {
        base = Prefs.serverUrl(c);
        device = Prefs.deviceId(c);
    }

    /** Uploads a recording and returns the transcription job ID. */
    String upload(File audio, int durationSec, String language) throws IOException {
        HttpURLConnection conn = open("/v1/recordings", "POST", 600_000);
        try {
            conn.setRequestProperty("content-type", "application/octet-stream");
            conn.setRequestProperty("x-duration-seconds", Integer.toString(durationSec));
            String lang = language.trim().toLowerCase(java.util.Locale.US).replace('-', '_');
            if (!lang.isEmpty()) conn.setRequestProperty("x-language", lang);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(audio.length());
            try (OutputStream out = conn.getOutputStream(); InputStream in = new FileInputStream(audio)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return finish(conn).getString("job");
        } catch (org.json.JSONException e) {
            throw new IOException("The server sent a reply the app could not read.", e);
        } finally {
            conn.disconnect();
        }
    }

    /** Returns the transcript, or null while the recording is still being transcribed. */
    String transcript(String job) throws IOException {
        HttpURLConnection conn = open("/v1/recordings/" + job, "GET", 60_000);
        try {
            JSONObject o = finish(conn);
            String status = o.optString("status");
            if ("completed".equals(status)) return o.optString("transcript");
            if ("error".equals(status)) throw new JobFailed(o.optString("message", "The recording could not be transcribed."));
            return null;
        } finally {
            conn.disconnect();
        }
    }

    String notes(String transcript, int style) throws IOException {
        HttpURLConnection conn = open("/v1/notes", "POST", 600_000);
        try {
            JSONObject body = new JSONObject().put("transcript", transcript).put("style", style);
            conn.setRequestProperty("content-type", "application/json");
            conn.setDoOutput(true);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            return finish(conn).getString("notes");
        } catch (org.json.JSONException e) {
            throw new IOException("The server sent a reply the app could not read.", e);
        } finally {
            conn.disconnect();
        }
    }

    /** Returns e.g. "34 of 120 minutes used this month". */
    String usage() throws IOException {
        HttpURLConnection conn = open("/v1/usage", "GET", 30_000);
        try {
            JSONObject o = finish(conn);
            return o.optInt("usedMinutes") + " of " + o.optInt("limitMinutes") + " recording minutes used this month";
        } finally {
            conn.disconnect();
        }
    }

    /** The server could not find or process this job; the recording must be uploaded again. */
    static final class JobFailed extends IOException {
        JobFailed(String m) { super(m); }
    }

    private HttpURLConnection open(String path, String method, int readTimeoutMs) throws IOException {
        if (!base.startsWith("https://")) throw new IOException("The server address in Settings must start with https://");
        HttpURLConnection conn = (HttpURLConnection) new URL(base + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(30_000);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestProperty("x-device-id", device);
        return conn;
    }

    private static JSONObject finish(HttpURLConnection conn) throws IOException {
        int code = conn.getResponseCode();
        String text = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
        JSONObject o;
        try {
            o = new JSONObject(text);
        } catch (org.json.JSONException e) {
            throw new IOException(code >= 400 ? "The server returned an error (" + code + "). Try again." : "The server sent a reply the app could not read.");
        }
        if (code >= 400) {
            String message = o.optString("message", "The server returned an error (" + code + ").");
            if (code == 404 && "not_found".equals(o.optString("error"))) throw new JobFailed(message);
            throw new IOException(message);
        }
        return o;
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
