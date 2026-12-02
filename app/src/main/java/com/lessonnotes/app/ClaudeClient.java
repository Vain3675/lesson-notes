package com.lessonnotes.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Minimal client for the Claude Messages API, with streaming and cost estimates. */
final class ClaudeClient {
    static final class Result {
        String text = "";
        JSONObject toolInput;
        String stopReason = "";
        double cost;

        boolean truncated() { return "max_tokens".equals(stopReason); }
    }

    interface Stream { void onText(String soFar); }

    private ClaudeClient() {}

    static JSONObject request(String model, int maxTokens, Object system, JSONArray messages) {
        try {
            return new JSONObject().put("model", model).put("max_tokens", maxTokens).put("system", system).put("messages", messages);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static JSONObject message(String role, String text) {
        try {
            return new JSONObject().put("role", role).put("content", text);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static JSONArray userMessage(String text) { return new JSONArray().put(message("user", text)); }

    /** Makes Claude answer by calling the given tool, which returns structured JSON. */
    static JSONObject forceTool(JSONObject body, JSONObject tool) throws JSONException {
        return body.put("tools", new JSONArray().put(tool))
                .put("tool_choice", new JSONObject().put("type", "tool").put("name", tool.getString("name")));
    }

    /** Sends a request. With a stream callback, text is delivered as it is written (on a background thread). */
    static Result send(String apiKey, String model, JSONObject body, Stream stream) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL("https://api.anthropic.com/v1/messages").openConnection();
        try {
            if (stream != null) body.put("stream", true);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(30_000);
            conn.setReadTimeout(stream != null ? 120_000 : 600_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("content-type", "application/json");
            conn.setRequestProperty("x-api-key", apiKey);
            conn.setRequestProperty("anthropic-version", "2023-06-01");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            if (code >= 400) throw new IOException(errorMessage(code, readAll(conn.getErrorStream())));

            Result r = new Result();
            long[] usage = new long[4]; // input, cache write, cache read, output
            if (stream != null) readStream(conn.getInputStream(), r, usage, stream);
            else readJson(readAll(conn.getInputStream()), r, usage);
            r.cost = cost(model, usage[0], usage[1], usage[2], usage[3]);
            return r;
        } catch (JSONException e) {
            throw new IOException("Could not read Claude's reply.", e);
        } finally {
            conn.disconnect();
        }
    }

    private static void readJson(String text, Result r, long[] usage) throws JSONException {
        JSONObject json = new JSONObject(text);
        JSONArray content = json.getJSONArray("content");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            JSONObject block = content.getJSONObject(i);
            String type = block.optString("type");
            if ("text".equals(type)) sb.append(block.optString("text"));
            else if ("tool_use".equals(type)) r.toolInput = block.optJSONObject("input");
        }
        r.text = sb.toString();
        r.stopReason = json.optString("stop_reason");
        usage(json.optJSONObject("usage"), usage);
    }

    private static void readStream(InputStream in, Result r, long[] usage, Stream stream) throws IOException, JSONException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.startsWith("data:")) continue;
            String data = line.substring(5).trim();
            if (data.isEmpty() || !data.startsWith("{")) continue;
            JSONObject ev = new JSONObject(data);
            switch (ev.optString("type")) {
                case "message_start": {
                    JSONObject m = ev.optJSONObject("message");
                    if (m != null) usage(m.optJSONObject("usage"), usage);
                    break;
                }
                case "content_block_delta": {
                    JSONObject d = ev.optJSONObject("delta");
                    if (d != null && "text_delta".equals(d.optString("type"))) {
                        sb.append(d.optString("text"));
                        stream.onText(sb.toString());
                    }
                    break;
                }
                case "message_delta": {
                    JSONObject d = ev.optJSONObject("delta");
                    if (d != null && !d.isNull("stop_reason")) r.stopReason = d.optString("stop_reason");
                    usage(ev.optJSONObject("usage"), usage);
                    break;
                }
                case "error": {
                    JSONObject err = ev.optJSONObject("error");
                    String type = err == null ? "" : err.optString("type");
                    if ("overloaded_error".equals(type)) throw new IOException("Claude is busy right now. Try again in a moment.");
                    throw new IOException("Claude stopped with an error" + (err == null ? "." : ": " + err.optString("message")));
                }
                default:
                    break;
            }
        }
        r.text = sb.toString();
        if (r.stopReason.isEmpty()) throw new IOException("The connection dropped before Claude finished. Try again.");
    }

    private static void usage(JSONObject u, long[] usage) {
        if (u == null) return;
        usage[0] = Math.max(usage[0], u.optLong("input_tokens"));
        usage[1] = Math.max(usage[1], u.optLong("cache_creation_input_tokens"));
        usage[2] = Math.max(usage[2], u.optLong("cache_read_input_tokens"));
        usage[3] = Math.max(usage[3], u.optLong("output_tokens"));
    }

    /** Estimated cost in US dollars from Anthropic's list prices. Returns 0 for models it has no price for. */
    static double cost(String model, long input, long cacheWrite, long cacheRead, long output) {
        double in, out, readMultiplier;
        if (model.startsWith("claude-haiku-5-5")) {
            boolean longPrompt = input + cacheWrite + cacheRead > 100_000;
            in = longPrompt ? 0.50 : 0.10;
            out = longPrompt ? 2.50 : 0.50;
            readMultiplier = 0.1;
        } else if (model.startsWith("claude-sonnet-5-5")) {
            in = 2;
            out = 10;
            readMultiplier = 0.05;
        } else if (model.startsWith("claude-opus-5-5")) {
            in = 4;
            out = 20;
            readMultiplier = 0.05;
        } else {
            return 0;
        }
        return (input * in + cacheWrite * in * 1.25 + cacheRead * in * readMultiplier + output * out) / 1_000_000.0;
    }

    private static String errorMessage(int code, String body) {
        String detail = "";
        try {
            detail = new JSONObject(body).getJSONObject("error").optString("message");
        } catch (Exception ignored) {
        }
        String lead;
        if (code == 401) lead = "Your API key was rejected. Check it in Settings.";
        else if (code == 404) lead = "That model was not found. Check the model in Settings.";
        else if (code == 429) lead = "Rate limit reached. Wait a moment and try again.";
        else if (code == 529 || code >= 500) lead = "Claude is busy right now. Try again in a moment.";
        else if (detail.toLowerCase(java.util.Locale.US).contains("credit")) lead = "Your Anthropic account is out of credit. Add credit at console.anthropic.com.";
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
