package com.lessonnotes.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Minimal client for the Claude Messages API. */
final class ClaudeClient {
    private static final String[] STYLE_PROMPTS = {
            "Write thorough, well organised notes that follow the order of the lesson. Use headings for each topic, "
                    + "bullet points for facts and explanations, and keep every definition, formula, date, name and example the teacher gave. "
                    + "End with a 'Key takeaways' section.",
            "Write a short summary: one paragraph giving the overview, then five to ten bullet points with the most important ideas.",
            "Write a study guide: concise notes by topic, then a 'Key terms' section with a one-line definition of each term, "
                    + "then a 'Practice questions' section with eight to twelve questions, then an 'Answers' section.",
            "Write flashcards covering everything worth memorising. Format each as a bullet: **Q:** the question, then on the next "
                    + "indented bullet **A:** the answer. Group the cards under a heading for each topic."
    };

    private ClaudeClient() {}

    static String systemPrompt(int style) {
        return "You turn a transcript of a lesson or lecture into study notes for the student who recorded it.\n"
                + "The transcript comes from automatic speech recognition: it has little punctuation, no speaker labels, and some "
                + "misheard words. Work out the intended meaning from context and silently fix obvious recognition errors. "
                + "Use only what is in the transcript; if a part is too garbled to understand, say so briefly instead of guessing. "
                + "Write in the same language as the transcript.\n\n"
                + STYLE_PROMPTS[style] + "\n\n"
                + "Format: the first line must be 'TITLE: ' followed by a short specific title for the lesson (at most eight words). "
                + "After that, write the notes in simple Markdown using only '##' and '###' headings, '-' bullets, numbered lists, "
                + "**bold** and *italic*. Do not use tables or code blocks, and do not add any preamble or closing remarks.";
    }

    static String generate(String apiKey, String model, int style, String transcript) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("model", model);
            body.put("max_tokens", 8000);
            body.put("system", systemPrompt(style));
            body.put("messages", new JSONArray().put(new JSONObject()
                    .put("role", "user")
                    .put("content", "Here is the lesson transcript:\n\n<transcript>\n" + transcript + "\n</transcript>")));
        } catch (Exception e) {
            throw new IOException(e);
        }

        HttpURLConnection conn = (HttpURLConnection) new URL("https://api.anthropic.com/v1/messages").openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(30_000);
            conn.setReadTimeout(600_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("content-type", "application/json");
            conn.setRequestProperty("x-api-key", apiKey);
            conn.setRequestProperty("anthropic-version", "2023-06-01");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            String text = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code >= 400) throw new IOException(errorMessage(code, text));

            JSONObject json = new JSONObject(text);
            JSONArray content = json.getJSONArray("content");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                JSONObject block = content.getJSONObject(i);
                if ("text".equals(block.optString("type"))) sb.append(block.optString("text"));
            }
            if (sb.length() == 0) throw new IOException("Claude returned an empty reply. Try again.");
            if ("max_tokens".equals(json.optString("stop_reason"))) {
                sb.append("\n\n*These notes were cut off because they reached the length limit. Try the short summary style.*");
            }
            return sb.toString();
        } catch (org.json.JSONException e) {
            throw new IOException("Could not read Claude's reply.", e);
        } finally {
            conn.disconnect();
        }
    }

    private static String errorMessage(int code, String body) {
        String detail = "";
        try {
            detail = new JSONObject(body).getJSONObject("error").optString("message");
        } catch (Exception ignored) {
        }
        String lead;
        if (code == 401) lead = "The API key was rejected. Check it in Settings.";
        else if (code == 404) lead = "The model was not found. Check the model in Settings.";
        else if (code == 429) lead = "Rate limit reached. Wait a moment and try again.";
        else if (code == 529 || code >= 500) lead = "Claude is busy right now. Try again in a moment.";
        else lead = "Request failed (" + code + ").";
        return detail.isEmpty() ? lead : lead + "\n\n" + detail;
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
