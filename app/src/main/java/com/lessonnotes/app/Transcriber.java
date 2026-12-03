package com.lessonnotes.app;

import android.content.Context;

import java.io.File;
import java.io.IOException;

/** Turns one saved piece of audio into text with on-phone Whisper or Groq Whisper. */
final class Transcriber implements AutoCloseable {
    private final Context app;
    private final String engine;
    private WhisperLocal whisper;
    /** Seconds of processing per second of audio, measured as pieces are transcribed. */
    private double speed = -1;

    private Transcriber(Context c, String engine) {
        this.app = c.getApplicationContext();
        this.engine = engine;
    }

    /** The best engine available now for audio that was recorded earlier, or null if none. */
    static String availableEngine(Context c) {
        String preferred = Prefs.engine(c);
        boolean local = WhisperLocal.supported() && WhisperLocal.modelReady(c);
        boolean groq = Prefs.hasGroqKey(c);
        if (Prefs.ENGINE_GROQ.equals(preferred) && groq) return Prefs.ENGINE_GROQ;
        if (local) return Prefs.ENGINE_LOCAL;
        if (groq) return Prefs.ENGINE_GROQ;
        return null;
    }

    static Transcriber open(Context c, String engine) throws IOException {
        Transcriber t = new Transcriber(c, engine);
        if (Prefs.ENGINE_LOCAL.equals(engine)) {
            long need = Device.modelRamMb(Prefs.whisperModel(c));
            if (Device.availRamMb(c) < need / 2) {
                throw new IOException("The phone is low on memory. Close some apps and try again.");
            }
            t.whisper = new WhisperLocal(WhisperLocal.modelFile(c));
        } else if (!Prefs.ENGINE_GROQ.equals(engine)) {
            throw new IOException("No transcription engine is set up. Choose on-phone Whisper or add a Groq key in Settings.");
        }
        return t;
    }

    boolean isLocal() { return whisper != null; }

    /** Processing seconds per audio second so far, or -1 before the first piece. */
    double speed() { return speed; }

    /**
     * Transcribes 16 kHz mono 16-bit PCM. Groq failures throw GroqClient exceptions so callers can
     * decide whether to retry; on-phone failures throw IOException.
     */
    String transcribe(File pcm, String prompt) throws IOException {
        long start = System.nanoTime();
        String text;
        if (whisper != null) {
            text = whisper.transcribePcm(pcm, Prefs.whisperLanguage(app), prompt);
        } else {
            File audio = new File(pcm.getParentFile(), pcm.getName() + ".m4a");
            String mime = "audio/mp4";
            try {
                try {
                    AudioCodec.encodeM4a(pcm, audio);
                } catch (Exception e) {
                    audio.delete();
                    audio = new File(pcm.getParentFile(), pcm.getName() + ".wav");
                    AudioCodec.writeWav(pcm, audio);
                    mime = "audio/wav";
                }
                text = GroqClient.transcribe(Prefs.groqKey(app), audio, mime, Prefs.whisperLanguage(app), prompt);
            } finally {
                audio.delete();
            }
        }
        double audioSec = pcm.length() / (2.0 * AudioCodec.RATE);
        if (audioSec > 1) {
            double s = (System.nanoTime() - start) / 1e9 / audioSec;
            speed = speed < 0 ? s : speed * 0.6 + s * 0.4;
        }
        return text;
    }

    @Override
    public void close() {
        if (whisper != null) whisper.close();
        whisper = null;
    }
}
