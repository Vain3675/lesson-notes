package com.lessonnotes.app;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

/** Whisper running on the phone itself (whisper.cpp): free, private and offline. */
final class WhisperLocal implements AutoCloseable {
    static final String[] SIZES = {"base", "small"};
    static final String[] SIZE_NAMES = {"Base: 60 MB download, faster", "Small: 190 MB download, more accurate"};
    private static final int[] SIZE_MB = {60, 190};
    private static final String MODEL_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/";

    private static Boolean supported;

    interface Progress {
        void update(long done, long total);
        boolean cancelled();
    }

    private long ctx;

    private static native long nativeInit(String path);
    private static native void nativeFree(long ctx);
    private static native byte[] nativeTranscribe(long ctx, float[] audio, int threads, String language, String prompt);

    /** True if this phone's processor can run the built-in Whisper (64-bit ARM with fp16 and dot-product). */
    static synchronized boolean supported() {
        if (supported != null) return supported;
        boolean ok = false;
        try {
            String features = cpuFeatures();
            if (Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a") && features.contains(" asimddp") && features.contains(" fphp")) {
                System.loadLibrary("lessonnotes_whisper");
                ok = true;
            }
        } catch (Throwable t) {
            ok = false;
        }
        supported = ok;
        return ok;
    }

    private static String cpuFeatures() {
        try {
            String info = new String(Files.readAllBytes(new File("/proc/cpuinfo").toPath()), StandardCharsets.UTF_8);
            for (String line : info.split("\n")) {
                if (line.startsWith("Features")) return " " + line.substring(line.indexOf(':') + 1).trim() + " ";
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    static int sizeIndex(Context c) {
        int i = Arrays.asList(SIZES).indexOf(Prefs.whisperModel(c));
        return i < 0 ? 0 : i;
    }

    static int sizeMb(Context c) { return SIZE_MB[sizeIndex(c)]; }

    /** English-only models are a little more accurate for English, so use them when the language is set to English. */
    static String fileName(Context c) {
        boolean english = "en".equals(Prefs.whisperLanguage(c));
        return "ggml-" + SIZES[sizeIndex(c)] + (english ? ".en" : "") + "-q5_1.bin";
    }

    private static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "models");
        d.mkdirs();
        return d;
    }

    static File modelFile(Context c) { return new File(dir(c), fileName(c)); }

    static boolean modelReady(Context c) {
        File f = modelFile(c);
        return f.exists() && f.length() > 20L * 1024 * 1024;
    }

    /** Downloads the chosen model, replacing any other model to save space. */
    static void download(Context c, Progress p) throws IOException {
        String name = fileName(c);
        File target = new File(dir(c), name);
        File part = new File(dir(c), name + ".part");
        HttpURLConnection conn = (HttpURLConnection) new URL(MODEL_URL + name).openConnection();
        try {
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(20_000);
            conn.setReadTimeout(60_000);
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null) throw new IOException("The model download was redirected without an address.");
                conn = (HttpURLConnection) new URL(new URL(MODEL_URL + name), location).openConnection();
                conn.setConnectTimeout(20_000);
                conn.setReadTimeout(60_000);
                code = conn.getResponseCode();
            }
            if (code != 200) throw new IOException("The model download failed (" + code + "). Try again later.");
            long total = conn.getContentLengthLong();
            long done = 0;
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                long lastReport = 0;
                while ((n = in.read(buf)) > 0) {
                    if (p.cancelled()) throw new IOException("Download cancelled.");
                    out.write(buf, 0, n);
                    done += n;
                    if (done - lastReport > 512 * 1024) {
                        p.update(done, total);
                        lastReport = done;
                    }
                }
            }
            if ((total > 0 && done != total) || done < 20L * 1024 * 1024) throw new IOException("The model download was incomplete. Try again.");
            if (!part.renameTo(target)) throw new IOException("Could not save the model.");
            p.update(done, total);
        } finally {
            conn.disconnect();
            part.delete();
        }
        File[] others = dir(c).listFiles();
        if (others != null) for (File f : others) if (!f.getName().equals(name)) f.delete();
        // Make sure the file actually loads before relying on it.
        try (WhisperLocal ignored = new WhisperLocal(target)) {
            // loaded fine
        } catch (IOException e) {
            target.delete();
            throw new IOException("The downloaded model could not be loaded. Try downloading it again.");
        }
    }

    WhisperLocal(File model) throws IOException {
        if (!supported()) throw new IOException("On-phone Whisper is not supported on this phone.");
        ctx = nativeInit(model.getAbsolutePath());
        if (ctx == 0) throw new IOException("The speech model could not be loaded.");
    }

    /** Transcribes 16 kHz mono 16-bit little-endian audio from a file. */
    String transcribePcm(File pcm, String language, String prompt) throws IOException {
        byte[] bytes;
        try (InputStream in = new FileInputStream(pcm)) {
            bytes = new byte[(int) pcm.length()];
            int off = 0, n;
            while (off < bytes.length && (n = in.read(bytes, off, bytes.length - off)) > 0) off += n;
        }
        ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] audio = new float[bytes.length / 2];
        for (int i = 0; i < audio.length; i++) audio[i] = bb.getShort() / 32768f;
        int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 2));
        byte[] out = nativeTranscribe(ctx, audio, threads, language, prompt);
        if (out == null) throw new IOException("Whisper could not transcribe part of the audio.");
        return new String(out, StandardCharsets.UTF_8).trim();
    }

    @Override
    public void close() {
        if (ctx != 0) {
            nativeFree(ctx);
            ctx = 0;
        }
    }
}
