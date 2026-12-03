package com.lessonnotes.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Records and transcribes a lesson as a foreground service with a "Recording" notification, so it keeps
 * going with the screen off, in other apps, or on other screens of this app until the student stops it.
 *
 * Three engines:
 *  - On-phone Whisper (whisper.cpp) and Groq Whisper: record audio, cut it into ~30 second pieces at
 *    pauses in speech, and transcribe each piece. Groq pieces wait on disk and retry if offline.
 *  - Phone: the phone's own speech recogniser, restarted after every pause in speech.
 *
 * The transcript is saved to a draft every few seconds in case anything crashes.
 */
public class LiveTranscribeService extends Service implements RecognitionListener {
    static final String MARK = "[★ marked important]";

    private static final String ACTION_START = "com.lessonnotes.app.START";
    private static final String ACTION_TOGGLE = "com.lessonnotes.app.TOGGLE";
    private static final String ACTION_MARK = "com.lessonnotes.app.MARK";
    private static final String CHANNEL = "recording";
    private static final int NOTIFICATION_ID = 1;
    private static final String LISTENING = "Listening…";

    private static LiveTranscribeService instance;
    private static Runnable listener;
    /** Why the last start attempt failed, for the recording screen to show. */
    static String startError;
    /** Set when a recording has been saved: the new lesson's ID, or "" if nothing was transcribed. */
    private static String finishedId;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final StringBuilder transcript = new StringBuilder();
    private String partial = "";
    private String status = "Starting…";
    private boolean paused, closed, muted, dirty, finishing, chunked;
    private String engine = Prefs.ENGINE_PHONE;
    private long elapsedMs, resumedAt, startedAt;
    private String subject = "";
    private double cost;
    private volatile float level;
    private PowerManager.WakeLock wakeLock;

    // Phone engine
    private SpeechRecognizer recognizer;
    private int failures;

    // Groq engine
    private static final class Chunk {
        File pcm;
        int marks;
        int seconds;
        float voiced;
    }

    private final LinkedBlockingQueue<Chunk> queue = new LinkedBlockingQueue<>();
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicInteger marks = new AtomicInteger();
    private volatile boolean capturing, stalled, abandon;
    private volatile String recentWords = "";
    private String stallReason = "";
    private Thread captureThread, uploader;
    private File chunkDir;
    private int seq;

    private final Runnable listen = this::startListening;
    private final Runnable autosave = new Runnable() {
        @Override public void run() {
            if (dirty) saveDraft();
            handler.postDelayed(this, 5000);
        }
    };

    // ---- API for the screens (main thread only) ----

    static boolean isRunning() { return instance != null; }
    static boolean isPaused() { return instance != null && instance.paused; }
    static boolean isFinishing() { return instance != null && instance.finishing; }
    /** True when the transcript arrives in ~30 second pieces (Whisper) rather than word by word. */
    static boolean usesChunks() { return instance != null && instance.chunked; }
    static boolean onPhoneWhisper() { return instance != null && Prefs.ENGINE_LOCAL.equals(instance.engine); }
    static float level() { return instance == null ? 0 : instance.level; }
    /** Pieces of audio recorded but not yet transcribed. */
    static int pendingParts() { return instance == null ? 0 : instance.pending.get(); }
    /** True when the last upload attempt failed (offline, rate-limited or key problem). */
    static boolean stalled() { return instance != null && instance.stalled; }
    static long elapsedMs() {
        LiveTranscribeService s = instance;
        if (s == null) return 0;
        return s.elapsedMs + (s.paused ? 0 : SystemClock.elapsedRealtime() - s.resumedAt);
    }
    static String text() { return instance == null ? "" : instance.transcript.toString(); }
    static String partialText() { return instance == null ? "" : instance.partial; }
    static String status() { return instance == null ? "" : instance.status; }
    static String subject() { return instance == null ? "" : instance.subject; }
    static void setListener(Runnable r) { listener = r; }
    /** Removes a listener only if it is still the current one, so screens handing over to each other don't clobber it. */
    static void clearListener(Runnable r) { if (listener == r) listener = null; }

    /** Returns and clears the result of the last finished recording (see finishedId). */
    static String consumeFinished() {
        String f = finishedId;
        finishedId = null;
        return f;
    }

    static void setSubject(String s) {
        if (instance != null) {
            instance.subject = s;
            instance.dirty = true;
        }
    }

    static void addCost(double usd) {
        if (instance != null) {
            instance.cost += usd;
            instance.dirty = true;
        }
    }

    static void start(Context c, String subject, String engine) {
        startError = null;
        finishedId = null;
        c.startForegroundService(new Intent(c, LiveTranscribeService.class).setAction(ACTION_START)
                .putExtra("subject", subject).putExtra("engine", engine));
    }

    static void togglePause() { if (instance != null && !instance.finishing) instance.toggle(); }
    static void markImportant() { if (instance != null && !instance.finishing) instance.mark(); }

    /**
     * Stops recording. The lesson is saved once the last pieces are transcribed; listen for
     * consumeFinished() to get its ID. Notes are started automatically when a Claude key is set.
     */
    static void finish() {
        LiveTranscribeService s = instance;
        if (s == null || s.finishing) return;
        if (!s.paused) s.elapsedMs += SystemClock.elapsedRealtime() - s.resumedAt;
        s.paused = true;
        s.finishing = true;
        s.stopCapture();
        s.setMuted(false);
        s.status = "Saving…";
        s.updateNotification();
        s.notifyListener();
        s.maybeFinalize();
    }

    /** While finishing offline: save now and leave out the pieces that couldn't be transcribed. */
    static void abandonPending() {
        if (instance != null) instance.abandon = true;
    }

    static void discard(Context c) {
        LiveTranscribeService s = instance;
        if (s == null) return;
        s.stopCapture();
        Draft.delete(c);
        s.shutdown();
    }

    // ---- service ----

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_TOGGLE.equals(action) || ACTION_MARK.equals(action)) {
            if (instance == this) {
                if (ACTION_TOGGLE.equals(action)) togglePause();
                else markImportant();
            } else {
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (instance == this) return START_NOT_STICKY;

        NotificationChannel ch = new NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);

        instance = this;
        String s = intent == null ? null : intent.getStringExtra("subject");
        subject = s == null ? "" : s;
        String requested = intent == null ? null : intent.getStringExtra("engine");
        engine = requested == null ? Prefs.engine(this) : requested;
        if (Prefs.ENGINE_LOCAL.equals(engine) && !(WhisperLocal.supported() && WhisperLocal.modelReady(this))) {
            engine = Prefs.hasGroqKey(this) ? Prefs.ENGINE_GROQ : Prefs.ENGINE_PHONE;
        }
        if (Prefs.ENGINE_GROQ.equals(engine) && !Prefs.hasGroqKey(this)) engine = Prefs.ENGINE_PHONE;
        chunked = !Prefs.ENGINE_PHONE.equals(engine);
        startedAt = System.currentTimeMillis();
        resumedAt = SystemClock.elapsedRealtime();
        status = chunked ? "Recording. The transcript fills in every 30 seconds or so." : LISTENING;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTIFICATION_ID, notification());
            }
        } catch (RuntimeException e) {
            instance = null;
            closed = true;
            startError = "Recording could not start. Open the app and try again.";
            stopSelf();
            notifyListener();
            return START_NOT_STICKY;
        }
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LessonNotes:recording");
        wakeLock.acquire(6 * 60 * 60 * 1000L);
        if (chunked) {
            chunkDir = new File(getFilesDir(), "chunks");
            chunkDir.mkdirs();
            File[] old = chunkDir.listFiles();
            if (old != null) for (File f : old) f.delete();
            uploader = new Thread(this::uploadLoop, "transcribe");
            uploader.start();
        }
        handler.postDelayed(autosave, 5000);
        startCapture();
        notifyListener();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (!closed && instance == this) {
            // Stopped by the system: keep what was transcribed so the next launch can recover it.
            commitPartial();
            saveDraft();
        }
        closed = true;
        capturing = false;
        if (uploader != null) uploader.interrupt();
        stopRecognition();
        setMuted(false);
        releaseWakeLock();
        if (instance == this) instance = null;
        notifyListener();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private void shutdown() {
        closed = true;
        capturing = false;
        handler.removeCallbacksAndMessages(null);
        if (uploader != null) uploader.interrupt();
        stopRecognition();
        setMuted(false);
        releaseWakeLock();
        if (chunkDir != null) {
            File[] files = chunkDir.listFiles();
            if (files != null) for (File f : files) f.delete();
        }
        instance = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        notifyListener();
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
    }

    private void maybeFinalize() {
        if (!finishing || closed) return;
        int left = pending.get();
        if (chunked && left > 0) {
            status = stalled
                    ? "Waiting to transcribe the last " + (left == 1 ? "part" : left + " parts") + ". " + stallReason
                    : "Transcribing the last " + (left == 1 ? "part" : left + " parts") + "…";
            updateNotification();
            notifyListener();
            return;
        }
        commitPartial();
        for (int i = marks.getAndSet(0); i > 0; i--) append(MARK);
        String text = transcript.toString().trim();
        String id = "";
        if (!text.replace(MARK, "").trim().isEmpty()) {
            Store.Lesson l = Store.create(this, null, text, (int) (elapsedMs / 1000), subject, "lesson");
            Store.addCost(this, l.id, cost);
            id = l.id;
            if (Prefs.hasApiKey(this)) NotesJob.start(this, id, Prefs.style(this));
        }
        finishedId = id;
        Draft.delete(this);
        shutdown();
    }

    private void toggle() {
        if (paused) {
            paused = false;
            resumedAt = SystemClock.elapsedRealtime();
            failures = 0;
            status = chunked ? "Recording" : LISTENING;
            startCapture();
        } else {
            elapsedMs += SystemClock.elapsedRealtime() - resumedAt;
            paused = true;
            stopCapture();
            setMuted(false);
            status = "Paused";
            dirty = true;
        }
        updateNotification();
        notifyListener();
    }

    private void mark() {
        if (chunked) {
            marks.incrementAndGet(); // placed after the text of the piece being recorded now
        } else {
            commitPartial();
            append(MARK);
        }
        dirty = true;
        Toast.makeText(this, "Marked as important", Toast.LENGTH_SHORT).show();
        notifyListener();
    }

    private void startCapture() {
        if (chunked) {
            capturing = true;
            captureThread = new Thread(this::captureLoop, "capture");
            captureThread.start();
        } else {
            setMuted(true);
            startListening();
        }
    }

    private void stopCapture() {
        if (chunked) {
            capturing = false;
            Thread t = captureThread;
            if (t != null) {
                try {
                    t.join(3000);
                } catch (InterruptedException ignored) {
                }
            }
            captureThread = null;
        } else {
            stopRecognition();
            commitPartial();
        }
        level = 0;
    }

    private void notifyListener() {
        if (listener != null) listener.run();
    }

    private void saveDraft() {
        String text = transcript.toString() + (partial.isEmpty() ? "" : " " + partial);
        Draft.save(this, text, elapsedMs(), startedAt, subject, cost);
        dirty = false;
    }

    private void commitPartial() {
        append(partial);
        partial = "";
    }

    private void append(String text) {
        if (text == null || text.isEmpty()) return;
        if (transcript.length() > 0) transcript.append(' ');
        transcript.append(text);
        dirty = true;
        int from = Math.max(0, transcript.length() - 600);
        recentWords = transcript.substring(from).replace(MARK, "");
    }

    // ---- notification ----

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, RecordActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mic)
                .setColor(getColor(R.color.rec))
                .setContentTitle(finishing ? "Saving recording" : paused ? "Recording paused" : "Recording")
                .setContentText(notificationText())
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE);
        if (!finishing) {
            b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, paused ? R.drawable.ic_play : R.drawable.ic_pause),
                    paused ? "Resume" : "Pause", service(ACTION_TOGGLE, 1)).build());
            b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_star),
                    "★ Important", service(ACTION_MARK, 2)).build());
        }
        if (!paused && !finishing) b.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - elapsedMs());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    private String notificationText() {
        if (finishing) return status;
        if (paused) return "Tap to return to Lesson Notes";
        if (stalled || (!LISTENING.equals(status) && !chunked)) return status;
        String t = transcript.toString().replace(MARK, "★").trim();
        if (t.isEmpty()) return chunked ? "The transcript fills in every 30 seconds or so" : "Listening… Tap to return to Lesson Notes";
        String[] words = t.split("\\s+");
        StringBuilder sb = new StringBuilder("…");
        for (int i = Math.max(0, words.length - 10); i < words.length; i++) sb.append(' ').append(words[i]);
        return sb.toString();
    }

    private PendingIntent service(String action, int code) {
        return PendingIntent.getService(this, code, new Intent(this, LiveTranscribeService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void updateNotification() {
        if (closed) return;
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification());
    }

    private void setStatus(String s) {
        if (s.equals(status)) return;
        status = s;
        updateNotification();
        notifyListener();
    }

    // ---- Groq engine: capture ----

    private void captureLoop() {
        int rate = AudioCodec.RATE;
        int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 4, rate * 2));
        } catch (RuntimeException e) {
            handler.post(() -> setStatus("The microphone could not be opened. Is another app using it?"));
            return;
        }
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            handler.post(() -> setStatus("The microphone could not be opened. Is another app using it?"));
            return;
        }
        short[] frame = new short[rate / 10];
        short[] buf = new short[rate * 42];
        int n = 0, frames = 0, voiced = 0;
        double sum = 0;
        try {
            rec.startRecording();
            while (capturing) {
                int r = rec.read(frame, 0, frame.length);
                if (r <= 0) {
                    SystemClock.sleep(20);
                    continue;
                }
                double rms = rms(frame, r);
                level = (float) Math.min(1.0, Math.log10(1 + rms) / 3.6);
                if (n + r > buf.length) {
                    cut(buf, n, frames, voiced);
                    n = 0;
                    frames = 0;
                    voiced = 0;
                    sum = 0;
                }
                System.arraycopy(frame, 0, buf, n, r);
                n += r;
                frames++;
                sum += rms;
                if (rms > 200) voiced++;
                double secs = n / (double) rate;
                boolean quiet = rms < Math.max(120, (sum / frames) * 0.45);
                if ((secs >= 25 && quiet) || secs >= 40) {
                    cut(buf, n, frames, voiced);
                    n = 0;
                    frames = 0;
                    voiced = 0;
                    sum = 0;
                }
            }
            if (n > rate / 2) cut(buf, n, frames, voiced);
        } catch (RuntimeException e) {
            handler.post(() -> setStatus("The microphone stopped unexpectedly. Pause and resume to try again."));
        } finally {
            try {
                rec.stop();
            } catch (RuntimeException ignored) {
            }
            rec.release();
            level = 0;
        }
    }

    private static double rms(short[] s, int n) {
        double acc = 0;
        for (int i = 0; i < n; i++) acc += (double) s[i] * s[i];
        return Math.sqrt(acc / Math.max(1, n));
    }

    /** Saves a piece of audio and queues it for transcription. Near-silent pieces are skipped. */
    private void cut(short[] buf, int n, int frames, int voiced) {
        float voicedFraction = frames == 0 ? 0 : voiced / (float) frames;
        if (voicedFraction < 0.03f) return;
        // Bring quiet recordings (a teacher across the room) up to a healthy level.
        int peak = 1;
        for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs((int) buf[i]));
        float gain = Math.min(6f, 26000f / peak);
        if (gain > 1.2f) {
            for (int i = 0; i < n; i++) buf[i] = (short) Math.max(-32768, Math.min(32767, Math.round(buf[i] * gain)));
        }
        Chunk c = new Chunk();
        c.pcm = new File(chunkDir, (seq++) + ".pcm");
        c.seconds = Math.round(n / (float) AudioCodec.RATE);
        c.voiced = voicedFraction;
        try {
            AudioCodec.writePcm(buf, n, c.pcm);
        } catch (Exception e) {
            handler.post(() -> setStatus("The phone is out of storage space, so part of the lesson was lost."));
            return;
        }
        c.marks = marks.getAndSet(0);
        pending.incrementAndGet();
        queue.offer(c);
        handler.post(this::notifyListener);
    }

    // ---- Groq engine: upload ----

    private static final Set<String> HALLUCINATIONS = new HashSet<>(Arrays.asList(
            "thankyou", "thanks", "thanksforwatching", "thankyouforwatching", "you", "bye", "byebye", "thankyousomuch",
            "thankyouverymuch", "pleasesubscribe", "subtitlesbytheamaraorgcommunity", "okay", "ok"));

    private void uploadLoop() {
        if (Prefs.ENGINE_LOCAL.equals(engine)) {
            localLoop();
            return;
        }
        while (!closed) {
            Chunk c;
            try {
                c = queue.poll(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (c == null) continue;
            String text = null;
            String problem = null;
            long backoff = 4000;
            while (!closed) {
                if (abandon) {
                    problem = "abandoned";
                    break;
                }
                File audio = null;
                try {
                    String mime = "audio/mp4";
                    audio = new File(chunkDir, c.pcm.getName().replace(".pcm", ".m4a"));
                    try {
                        AudioCodec.encodeM4a(c.pcm, audio);
                    } catch (Exception e) {
                        audio.delete();
                        audio = new File(chunkDir, c.pcm.getName().replace(".pcm", ".wav"));
                        AudioCodec.writeWav(c.pcm, audio);
                        mime = "audio/wav";
                    }
                    String prompt = recentWords;
                    if (prompt.length() > 400) prompt = prompt.substring(prompt.indexOf(' ', prompt.length() - 400) + 1);
                    text = GroqClient.transcribe(Prefs.groqKey(this), audio, mime, Prefs.whisperLanguage(this), prompt.trim());
                    stalled = false;
                    break;
                } catch (GroqClient.Rejected e) {
                    problem = e.getMessage();
                    break;
                } catch (GroqClient.AuthException e) {
                    stalledStatus(e.getMessage());
                    if (!sleep(15_000)) return;
                } catch (GroqClient.RateLimited e) {
                    stalledStatus("Groq's free limit was reached for now; the transcript will catch up shortly.");
                    if (!sleep(e.waitMs)) return;
                } catch (Exception e) {
                    stalledStatus("No connection. The transcript will catch up when you're back online.");
                    if (!sleep(backoff)) return;
                    backoff = Math.min(backoff * 2, 60_000);
                } finally {
                    if (audio != null) audio.delete();
                }
            }
            c.pcm.delete();
            String t = text;
            String p = problem;
            handler.post(() -> onChunkDone(c, t, p));
        }
    }

    /** On-phone Whisper: transcribe each piece in order on this thread. */
    private void localLoop() {
        WhisperLocal whisper = null;
        String loadError = null;
        try {
            whisper = new WhisperLocal(WhisperLocal.modelFile(this));
        } catch (Exception e) {
            loadError = Ui.errorText(e);
            String msg = loadError;
            handler.post(() -> setStatus(msg + " Try downloading the model again in Settings."));
        }
        try {
            while (!closed) {
                Chunk c;
                try {
                    c = queue.poll(1, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    return;
                }
                if (c == null) continue;
                String text = null;
                String problem = loadError;
                if (whisper != null && !abandon) {
                    try {
                        String prompt = recentWords;
                        if (prompt.length() > 400) prompt = prompt.substring(prompt.indexOf(' ', prompt.length() - 400) + 1);
                        text = whisper.transcribePcm(c.pcm, Prefs.whisperLanguage(this), prompt.trim());
                    } catch (Exception e) {
                        problem = Ui.errorText(e);
                    }
                } else if (abandon) {
                    problem = "abandoned";
                }
                c.pcm.delete();
                String t = text;
                String p = problem;
                handler.post(() -> onChunkDone(c, t, p));
            }
        } finally {
            if (whisper != null) whisper.close();
        }
    }

    private boolean sleep(long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        while (SystemClock.elapsedRealtime() < end) {
            if (closed || abandon) return !closed;
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return !closed;
    }

    private void stalledStatus(String s) {
        stalled = true;
        handler.post(() -> {
            stallReason = s;
            if (finishing) {
                maybeFinalize();
            } else {
                setStatus(s);
            }
        });
    }

    private void onChunkDone(Chunk c, String text, String problem) {
        if (closed) return;
        pending.decrementAndGet();
        if (text != null) {
            String clean = text.trim();
            String norm = clean.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
            boolean junk = HALLUCINATIONS.contains(norm) && c.voiced < 0.5f;
            if (!junk && !clean.isEmpty()) append(clean);
        } else if (problem != null) {
            append("[⚠ about " + Math.max(1, c.seconds) + " seconds could not be transcribed]");
        }
        for (int i = 0; i < c.marks; i++) append(MARK);
        if (pending.get() == 0) stalled = false;
        if (!finishing && !stalled) status = paused ? "Paused" : "Recording";
        updateNotification();
        notifyListener();
        maybeFinalize();
    }

    // ---- Phone engine: recogniser loop ----

    private void startListening() {
        if (paused || closed || chunked) return;
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(this);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L);
        String lang = Prefs.language(this);
        if (!lang.isEmpty()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        try {
            recognizer.startListening(i);
        } catch (RuntimeException e) {
            restart(1000, true);
        }
    }

    private void restart(long delayMs, boolean fresh) {
        if (paused || closed) return;
        if (fresh) destroyRecognizer();
        handler.removeCallbacks(listen);
        handler.postDelayed(listen, delayMs);
    }

    private void stopRecognition() {
        handler.removeCallbacks(listen);
        destroyRecognizer();
    }

    private void destroyRecognizer() {
        if (recognizer != null) {
            try {
                recognizer.cancel();
                recognizer.destroy();
            } catch (RuntimeException ignored) {
            }
            recognizer = null;
        }
    }

    /** The phone recogniser beeps every time it restarts; silence media volume while it runs. */
    private void setMuted(boolean mute) {
        if (mute == muted) return;
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            muted = mute;
        } catch (RuntimeException ignored) {
        }
    }

    private static String first(Bundle b) {
        if (b == null) return "";
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list == null || list.isEmpty() || list.get(0) == null ? "" : list.get(0).trim();
    }

    @Override
    public void onResults(Bundle results) {
        if (paused || closed) return;
        partial = "";
        append(first(results));
        failures = 0;
        status = LISTENING;
        updateNotification();
        notifyListener();
        restart(50, false);
    }

    @Override
    public void onPartialResults(Bundle results) {
        if (paused || closed) return;
        String text = first(results);
        if (!text.isEmpty()) {
            partial = text;
            notifyListener();
        }
    }

    @Override
    public void onRmsChanged(float rmsdB) {
        level = Math.max(0f, Math.min(1f, (rmsdB + 2f) / 12f));
    }

    @Override
    public void onError(int error) {
        if (paused || closed) return;
        commitPartial();
        long backoff = ++failures > 10 ? 3000 : 0;
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                failures = 0;
                setStatus(LISTENING);
                restart(50, false);
                break;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                setStatus("Android blocked the microphone. Open Lesson Notes, or add a free Groq key in Settings.");
                restart(5000, true);
                break;
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
            case SpeechRecognizer.ERROR_SERVER:
            case 11: // ERROR_SERVER_DISCONNECTED
                setStatus("Speech recognition lost its connection. Retrying…");
                restart(2000 + backoff, true);
                break;
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                restart(1000 + backoff, true);
                break;
            case 10: // ERROR_TOO_MANY_REQUESTS
                restart(5000, true);
                break;
            case 12: // ERROR_LANGUAGE_NOT_SUPPORTED
            case 13: // ERROR_LANGUAGE_UNAVAILABLE
                toggle();
                status = "That lesson language is not available on this phone. Change it in Settings.";
                updateNotification();
                break;
            default:
                restart(500 + backoff, true);
        }
        notifyListener();
    }

    @Override public void onReadyForSpeech(Bundle params) {}
    @Override public void onBeginningOfSpeech() {}
    @Override public void onBufferReceived(byte[] buffer) {}
    @Override public void onEndOfSpeech() {}
    @Override public void onEvent(int eventType, Bundle params) {}
}
