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
import android.media.AudioRecordingConfiguration;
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

import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Records and transcribes a lesson as a foreground service with a "Recording" notification, so it keeps
 * going with the screen off, in other apps, or on other screens of this app until the student stops it.
 *
 * Whisper engines (on the phone, or Groq): audio is written to disk continuously, cut into 20–40 second
 * pieces at pauses in speech, and each piece is transcribed in order. Every piece stays on disk until its
 * text is saved, so a crash loses at most the last second of audio. The phone engine uses the phone's own
 * speech recogniser and keeps no audio. The transcript is saved to a draft every few seconds.
 */
public class LiveTranscribeService extends Service implements RecognitionListener {
    static final String MARK = "[★ marked important]";

    private static final String ACTION_START = "com.lessonnotes.app.START";
    private static final String ACTION_TOGGLE = "com.lessonnotes.app.TOGGLE";
    private static final String ACTION_MARK = "com.lessonnotes.app.MARK";
    private static final String CHANNEL = "recording";
    private static final int NOTIFICATION_ID = 1;
    private static final String LISTENING = "Listening…";
    private static final int RATE = AudioCodec.RATE;
    private static final int FRAME = RATE / 10; // 100 ms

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
    private File sessionDir;

    // Phone engine
    private SpeechRecognizer recognizer;
    private int failures;
    private int lastStampSec = -1000;

    // Whisper engines
    private final LinkedBlockingQueue<Chunks.Chunk> queue = new LinkedBlockingQueue<>();
    private final AtomicInteger pendingSec = new AtomicInteger();
    private final AtomicInteger pendingParts = new AtomicInteger();
    private final AtomicInteger marks = new AtomicInteger();
    private volatile boolean capturing, stalled, deferRest, silenced;
    private volatile double speed = -1;
    private volatile String recentText = "";
    private String stallReason = "";
    private long capturedSamples;
    private int seq;
    private Thread captureThread, worker;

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
    static float level() { return instance == null ? 0 : instance.level; }
    /** True when the transcript arrives in pieces (Whisper) rather than word by word. */
    static boolean usesChunks() { return instance != null && instance.chunked; }
    static boolean onPhoneWhisper() { return instance != null && Prefs.ENGINE_LOCAL.equals(instance.engine); }
    static int pendingParts() { return instance == null ? 0 : instance.pendingParts.get(); }
    static int pendingSeconds() { return instance == null ? 0 : instance.pendingSec.get(); }
    /** Estimated seconds until the transcript catches up, or -1 if unknown. */
    static int etaSeconds() {
        LiveTranscribeService s = instance;
        if (s == null || s.speed < 0) return -1;
        return (int) Math.ceil(s.pendingSec.get() * s.speed);
    }
    /** True when the last transcription attempt failed (offline, rate-limited, key or model problem). */
    static boolean stalled() { return instance != null && instance.stalled; }
    /** True while a call or another app has taken the microphone. */
    static boolean silenced() { return instance != null && instance.silenced; }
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
     * Stops recording. The lesson is saved once the last pieces are transcribed (or straight away with
     * finishLater); consumeFinished() then gives its ID. Notes start automatically when a Claude key is set.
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

    /** While finishing: save the lesson now and transcribe the remaining audio in the background. */
    static void finishLater() {
        LiveTranscribeService s = instance;
        if (s == null || !s.finishing || s.deferRest) return;
        s.deferRest = true;
        s.status = "Saving the lesson…";
        s.notifyListener();
        if (s.worker == null || !s.worker.isAlive()) s.finalizeLesson();
    }

    static void discard(Context c) {
        LiveTranscribeService s = instance;
        if (s == null) return;
        s.closed = true;
        s.stopCapture();
        Draft.delete(c);
        s.shutdown();
    }

    /** After a crash: keeps audio that was being captured as the last saved piece, if it's long enough. */
    static void salvageLiveAudio(Context c) {
        File dir = Draft.dir(c);
        File live = new File(dir, "live.pcm");
        if (!live.exists()) return;
        try {
            if (live.length() >= RATE * 2) {
                int startSec = 0;
                int nextSeq = 0;
                try {
                    JSONObject o = new JSONObject(new String(Files.readAllBytes(new File(dir, "live.json").toPath()), StandardCharsets.UTF_8));
                    startSec = o.optInt("startSec");
                    nextSeq = o.optInt("seq");
                } catch (Exception ignored) {
                }
                for (Chunks.Chunk ch : Chunks.list(dir)) nextSeq = Math.max(nextSeq, ch.seq + 1);
                Chunks.Chunk ch = new Chunks.Chunk();
                ch.seq = nextSeq;
                ch.pcm = new File(dir, Chunks.name(nextSeq) + ".pcm");
                ch.startSec = startSec;
                ch.seconds = Math.round(live.length() / (2f * RATE));
                ch.voiced = 1;
                if (live.renameTo(ch.pcm)) Chunks.writeMeta(ch);
            }
        } finally {
            live.delete();
            new File(dir, "live.json").delete();
        }
    }

    // ---- service lifecycle ----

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

        // Anything left from a session that crashed becomes its own lesson before we reuse the folder.
        Draft.recover(this);

        NotificationChannel ch = new NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);

        String s = intent == null ? null : intent.getStringExtra("subject");
        subject = s == null ? "" : s;
        String requested = intent == null ? null : intent.getStringExtra("engine");
        engine = requested == null ? Prefs.engine(this) : requested;
        if (Prefs.ENGINE_LOCAL.equals(engine) && !(WhisperLocal.supported() && WhisperLocal.modelReady(this))) {
            engine = Prefs.hasGroqKey(this) ? Prefs.ENGINE_GROQ : Prefs.ENGINE_PHONE;
        }
        if (Prefs.ENGINE_GROQ.equals(engine) && !Prefs.hasGroqKey(this)) engine = Prefs.ENGINE_PHONE;
        chunked = !Prefs.ENGINE_PHONE.equals(engine);
        sessionDir = Draft.dir(this);

        instance = this;
        startedAt = System.currentTimeMillis();
        resumedAt = SystemClock.elapsedRealtime();
        status = chunked ? "Recording" : LISTENING;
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
        wakeLock.acquire(8 * 60 * 60 * 1000L);
        saveDraft();
        if (chunked) {
            worker = new Thread(this::transcribeLoop, "transcribe");
            worker.start();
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
            // Stopped by the system: keep the transcript and audio so the next launch can recover them.
            capturing = false;
            joinCapture();
            commitPartial();
            saveDraft();
        }
        closed = true;
        capturing = false;
        if (worker != null) worker.interrupt();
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
        if (worker != null) worker.interrupt();
        stopRecognition();
        setMuted(false);
        releaseWakeLock();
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
        if (!finishing || closed || deferRest) return;
        int left = pendingParts.get();
        if (chunked && left > 0) {
            int eta = etaSeconds();
            String amount = Chunks.clock(pendingSec.get()) + " of audio";
            status = stalled ? "Waiting to transcribe the last " + amount + ". " + stallReason
                    : "Transcribing the last " + amount + (eta > 0 ? ", about " + friendly(eta) + " left" : "") + "…";
            updateNotification();
            notifyListener();
            return;
        }
        finalizeLesson();
    }

    private static String friendly(int sec) {
        return sec < 60 ? sec + " seconds" : (sec + 59) / 60 + (sec < 120 ? " minute" : " minutes");
    }

    /** Saves the lesson. Audio not yet transcribed moves with it and is transcribed in the background. */
    private void finalizeLesson() {
        if (closed) return;
        closed = true;
        capturing = false;
        if (worker != null) worker.interrupt();
        commitPartial();
        for (int i = marks.getAndSet(0); i > 0; i--) appendInline(MARK);
        String text = transcript.toString().trim();
        boolean hasAudio = !Chunks.list(sessionDir).isEmpty();
        String id = "";
        if (!text.replace(MARK, "").trim().isEmpty() || hasAudio) {
            Store.Lesson l = Store.create(this, null, text, (int) (elapsedMs / 1000), subject, "lesson");
            int moved = Draft.moveAudio(this, l.id);
            double c = cost;
            Store.update(this, l.id, x -> {
                x.costUsd += c;
                x.pendingSec = moved;
            });
            id = l.id;
            if (moved > 0) PendingJob.start(this, id);
            else if (Prefs.hasApiKey(this)) NotesJob.start(this, id, Prefs.style(this));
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
            appendInline(MARK);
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
            joinCapture();
        } else {
            stopRecognition();
            commitPartial();
        }
        level = 0;
    }

    private void joinCapture() {
        Thread t = captureThread;
        if (t != null) {
            try {
                t.join(3000);
            } catch (InterruptedException ignored) {
            }
        }
        captureThread = null;
    }

    private void notifyListener() {
        if (listener != null) listener.run();
    }

    private void saveDraft() {
        String text = transcript.toString() + (partial.isEmpty() ? "" : " " + partial);
        Draft.save(this, text, elapsedMs(), startedAt, subject, cost, marks.get());
        dirty = false;
    }

    private void commitPartial() {
        if (!partial.isEmpty()) appendPhone(partial);
        partial = "";
    }

    /** Adds text to the current paragraph. */
    private void appendInline(String text) {
        if (text == null || text.isEmpty()) return;
        if (transcript.length() > 0) transcript.append(' ');
        transcript.append(text);
        changed();
    }

    /** Starts a new timestamped paragraph. */
    private void appendParagraph(int sec, String text) {
        if (transcript.length() > 0) transcript.append("\n\n");
        transcript.append(Chunks.stamp(sec)).append(' ').append(text);
        changed();
    }

    /** Phone engine: a new timestamped paragraph about once a minute. */
    private void appendPhone(String text) {
        if (text.isEmpty()) return;
        int sec = (int) (elapsedMs() / 1000);
        if (sec - lastStampSec >= 60) {
            lastStampSec = sec;
            appendParagraph(sec, text);
        } else {
            appendInline(text);
        }
    }

    private void changed() {
        dirty = true;
        int from = Math.max(0, transcript.length() - 600);
        recentText = transcript.substring(from);
    }

    // ---- notification ----

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, RecordActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mic)
                .setColor(getColor(R.color.rec))
                .setContentTitle(finishing ? "Saving recording" : paused ? "Recording paused" : silenced ? "Recording: microphone busy" : "Recording")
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
        if (silenced || stalled || (!LISTENING.equals(status) && !"Recording".equals(status))) return status;
        String t = Chunks.stripTimestamps(transcript.toString()).replace(MARK, "★").trim();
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

    // ---- Whisper engines: capture ----

    private void captureLoop() {
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 4, RATE * 2));
        } catch (RuntimeException e) {
            micProblem("The microphone could not be opened. Is another app using it?");
            return;
        }
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            micProblem("The microphone could not be opened. Is another app using it?");
            return;
        }
        AudioManager.AudioRecordingCallback callback = null;
        if (Build.VERSION.SDK_INT >= 29) {
            int session = rec.getAudioSessionId();
            callback = new AudioManager.AudioRecordingCallback() {
                @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                    for (AudioRecordingConfiguration cfg : configs) {
                        if (cfg.getClientAudioSessionId() == session) {
                            boolean s = cfg.isClientSilenced();
                            if (s != silenced) {
                                silenced = s;
                                handler.post(() -> setStatus(s ? "A call or another app is using the microphone. Recording continues when it's free."
                                        : "Recording"));
                            }
                        }
                    }
                }
            };
            rec.registerAudioRecordingCallback(getMainExecutor(), callback);
        }

        short[] frame = new short[FRAME];
        short[] buf = new short[RATE * 42];
        float[] rms = new float[420];
        int n = 0, frames = 0;
        float noise = -1;
        File live = new File(sessionDir, "live.pcm");
        OutputStream liveOut = null;
        byte[] bytes = new byte[FRAME * 2];
        long framesSinceCheck = 0;
        try {
            liveOut = openLive(live, (int) (capturedSamples / RATE));
            rec.startRecording();
            while (capturing) {
                int r = rec.read(frame, 0, FRAME);
                if (r <= 0) {
                    SystemClock.sleep(20);
                    continue;
                }
                double e = rmsOf(frame, r);
                level = (float) Math.min(1.0, Math.log10(1 + e) / 3.6);
                // Background noise level, quick to fall and slow to rise.
                if (noise < 0) noise = (float) e;
                else if (e < noise) noise = noise * 0.7f + (float) e * 0.3f;
                else noise = noise * 0.995f + (float) e * 0.005f;

                System.arraycopy(frame, 0, buf, n, r);
                n += r;
                rms[frames++] = (float) e;
                capturedSamples += r;
                if (liveOut != null) {
                    for (int i = 0; i < r; i++) {
                        bytes[2 * i] = (byte) frame[i];
                        bytes[2 * i + 1] = (byte) (frame[i] >> 8);
                    }
                    liveOut.write(bytes, 0, r * 2);
                    if (frames % 10 == 0) liveOut.flush();
                }
                if (++framesSinceCheck >= 300) {
                    framesSinceCheck = 0;
                    if (Device.freeStorageMb(this) < 40) {
                        handler.post(() -> {
                            if (!paused) toggle();
                            status = "Paused: the phone is almost out of storage. Free some space, then resume.";
                            updateNotification();
                            notifyListener();
                        });
                        break;
                    }
                }

                float threshold = Math.max(150f, noise * 2.5f);
                int cutFrame = -1;
                if (frames >= 200 && frames >= 4) {
                    // At least 20 s: cut after 400 ms of quiet.
                    boolean quiet = true;
                    for (int i = frames - 4; i < frames; i++) if (rms[i] > threshold) quiet = false;
                    if (quiet) cutFrame = frames - 2;
                }
                if (cutFrame < 0 && frames >= 400) {
                    // 40 s without a pause: cut at the quietest moment of the last 20 s.
                    float best = Float.MAX_VALUE;
                    for (int i = 200; i < frames - 2; i++) {
                        float s = rms[i] + rms[i + 1] + rms[i + 2];
                        if (s < best) {
                            best = s;
                            cutFrame = i + 1;
                        }
                    }
                    if (cutFrame < 0) cutFrame = frames;
                }
                if (cutFrame > 0) {
                    int cutSamples = Math.min(n, cutFrame * FRAME);
                    int voiced = 0;
                    for (int i = 0; i < cutFrame && i < frames; i++) if (rms[i] > threshold) voiced++;
                    int startSec = (int) ((capturedSamples - n) / RATE);
                    saveChunk(buf, cutSamples, voiced / (float) Math.max(1, cutFrame), startSec);
                    // Keep what came after the cut for the next piece.
                    int rest = n - cutSamples;
                    System.arraycopy(buf, cutSamples, buf, 0, rest);
                    int restFrames = frames - cutFrame;
                    System.arraycopy(rms, cutFrame, rms, 0, Math.max(0, restFrames));
                    n = rest;
                    frames = Math.max(0, restFrames);
                    if (liveOut != null) liveOut.close();
                    liveOut = openLive(live, (int) ((capturedSamples - n) / RATE));
                    if (liveOut != null && n > 0) {
                        byte[] restBytes = new byte[n * 2];
                        for (int i = 0; i < n; i++) {
                            restBytes[2 * i] = (byte) buf[i];
                            restBytes[2 * i + 1] = (byte) (buf[i] >> 8);
                        }
                        liveOut.write(restBytes);
                    }
                }
            }
            if (n > RATE / 2) {
                int voiced = 0;
                float threshold = Math.max(150f, noise * 2.5f);
                for (int i = 0; i < frames; i++) if (rms[i] > threshold) voiced++;
                saveChunk(buf, n, voiced / (float) Math.max(1, frames), (int) ((capturedSamples - n) / RATE));
            }
        } catch (IOException e) {
            micProblem("Audio could not be saved. Is the phone out of storage?");
        } catch (RuntimeException e) {
            micProblem("The microphone stopped unexpectedly. Pause and resume to try again.");
        } finally {
            try {
                if (liveOut != null) liveOut.close();
            } catch (IOException ignored) {
            }
            live.delete();
            new File(sessionDir, "live.json").delete();
            if (callback != null && Build.VERSION.SDK_INT >= 29) rec.unregisterAudioRecordingCallback(callback);
            try {
                rec.stop();
            } catch (RuntimeException ignored) {
            }
            rec.release();
            level = 0;
        }
    }

    private OutputStream openLive(File live, int startSec) {
        try {
            JSONObject o = new JSONObject().put("startSec", startSec).put("seq", seq);
            Files.write(new File(sessionDir, "live.json").toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
            return new BufferedOutputStream(new FileOutputStream(live, false), 64 * 1024);
        } catch (Exception e) {
            return null; // recording continues; only crash recovery of the newest seconds is lost
        }
    }

    private void micProblem(String msg) {
        handler.post(() -> setStatus(msg));
    }

    private static double rmsOf(short[] s, int n) {
        double acc = 0;
        for (int i = 0; i < n; i++) acc += (double) s[i] * s[i];
        return Math.sqrt(acc / Math.max(1, n));
    }

    /** Saves a piece of audio and queues it for transcription. Near-silent pieces are skipped. */
    private void saveChunk(short[] buf, int n, float voicedFraction, int startSec) throws IOException {
        if (voicedFraction < 0.03f) return;
        short[] audio = java.util.Arrays.copyOf(buf, n);
        // Bring quiet recordings (a teacher across the room) up to a healthy level.
        int peak = 1;
        for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs((int) audio[i]));
        float gain = Math.min(6f, 26000f / peak);
        if (gain > 1.2f) {
            for (int i = 0; i < n; i++) audio[i] = (short) Math.max(-32768, Math.min(32767, Math.round(audio[i] * gain)));
        }
        Chunks.Chunk c = new Chunks.Chunk();
        c.seq = seq++;
        c.pcm = new File(sessionDir, Chunks.name(c.seq) + ".pcm");
        c.seconds = Math.round(n / (float) RATE);
        c.startSec = startSec;
        c.voiced = voicedFraction;
        c.marks = marks.getAndSet(0);
        AudioCodec.writePcm(audio, n, c.pcm);
        Chunks.writeMeta(c);
        pendingParts.incrementAndGet();
        pendingSec.addAndGet(c.seconds);
        queue.offer(c);
        handler.post(this::notifyListener);
    }

    // ---- Whisper engines: transcription ----

    private void transcribeLoop() {
        Transcriber t = null;
        try {
            while (true) {
                if (deferRest) {
                    handler.post(this::finalizeLesson);
                    return;
                }
                if (closed) return;
                Chunks.Chunk c;
                try {
                    c = queue.poll(500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    if (deferRest) continue;
                    return;
                }
                if (c == null) continue;
                String text = null;
                String problem = null;
                long backoff = 4000;
                while (!closed && !deferRest) {
                    try {
                        if (t == null) t = Transcriber.open(this, engine);
                        text = t.transcribe(c.pcm, Chunks.prompt(subject, recentText));
                        if (t.speed() >= 0) speed = t.speed();
                        stalled = false;
                        break;
                    } catch (GroqClient.Rejected e) {
                        problem = e.getMessage();
                        break;
                    } catch (GroqClient.AuthException e) {
                        stalledStatus(e.getMessage());
                        if (!sleep(15_000)) break;
                    } catch (GroqClient.RateLimited e) {
                        stalledStatus("Groq's free limit was reached for now; the transcript will catch up shortly.");
                        if (!sleep(e.waitMs)) break;
                    } catch (IOException e) {
                        if (t != null && t.isLocal()) {
                            problem = Ui.errorText(e);
                            break;
                        }
                        // On-phone model failed to load, or no connection for Groq: keep the audio and retry.
                        stalledStatus(t == null && Prefs.ENGINE_LOCAL.equals(engine)
                                ? Ui.errorText(e) : "No connection. The transcript will catch up when you're back online.");
                        if (!sleep(backoff)) break;
                        backoff = Math.min(backoff * 2, 60_000);
                    } catch (RuntimeException e) {
                        problem = "Part of the audio could not be transcribed.";
                        break;
                    }
                }
                if (text == null && problem == null) continue; // deferred: the audio stays on disk
                Chunks.delete(c);
                String tx = text;
                String p = problem;
                handler.post(() -> onChunkDone(c, tx, p));
            }
        } finally {
            if (t != null) t.close();
        }
    }

    private boolean sleep(long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        while (SystemClock.elapsedRealtime() < end) {
            if (closed || deferRest) return false;
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return true;
    }

    private void stalledStatus(String s) {
        stalled = true;
        handler.post(() -> {
            stallReason = s;
            if (finishing) maybeFinalize();
            else setStatus(s);
        });
    }

    private void onChunkDone(Chunks.Chunk c, String text, String problem) {
        if (closed) return;
        pendingParts.decrementAndGet();
        pendingSec.addAndGet(-c.seconds);
        if (text != null) {
            String clean = Chunks.clean(text, c.voiced);
            if (!clean.isEmpty()) appendParagraph(c.startSec, clean);
        } else if (problem != null) {
            appendParagraph(c.startSec, "[⚠ about " + Math.max(1, c.seconds) + " seconds could not be transcribed]");
        }
        for (int i = 0; i < c.marks; i++) appendInline(MARK);
        if (pendingParts.get() == 0) stalled = false;
        if (!finishing && !stalled && !silenced) status = paused ? "Paused" : "Recording";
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
            Prefs.setMutedByApp(this, mute);
        } catch (RuntimeException ignored) {
        }
    }

    /** If the app died while it had muted media volume, turn it back on. */
    static void restoreVolume(Context c) {
        if (isRunning() || !Prefs.mutedByApp(c)) return;
        try {
            ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
        } catch (RuntimeException ignored) {
        }
        Prefs.setMutedByApp(c, false);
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
        appendPhone(first(results));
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
                setStatus("Android blocked the microphone. Open Lesson Notes, or switch to Whisper in Settings.");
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
