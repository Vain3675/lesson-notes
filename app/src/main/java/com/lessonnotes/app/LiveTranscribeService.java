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
import android.media.AudioManager;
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

import java.util.ArrayList;

/**
 * Transcribes the lesson live with the phone's speech recogniser. Runs as a foreground service with a
 * "Recording" notification, so it keeps going with the screen off, in other apps, or on other screens
 * of this app, until the student stops it. The recogniser ends after each pause in speech, so it is
 * restarted in a loop. The transcript is saved to a draft every few seconds in case anything crashes.
 */
public class LiveTranscribeService extends Service implements RecognitionListener {
    static final String MARK = "[★ marked important]";

    private static final String ACTION_START = "com.lessonnotes.app.START";
    private static final String ACTION_TOGGLE = "com.lessonnotes.app.TOGGLE";
    private static final String ACTION_MARK = "com.lessonnotes.app.MARK";
    private static final String CHANNEL = "recording";
    private static final int NOTIFICATION_ID = 1;

    private static LiveTranscribeService instance;
    private static Runnable listener;
    /** Why the last start attempt failed, for the recording screen to show. */
    static String startError;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final StringBuilder transcript = new StringBuilder();
    private String partial = "";
    private String status = "Starting…";
    private boolean paused, closed, muted, dirty;
    private long elapsedMs, resumedAt, startedAt;
    private String subject = "";
    private double cost;
    private int failures;
    private SpeechRecognizer recognizer;
    private PowerManager.WakeLock wakeLock;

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

    static void start(Context c, String subject) {
        startError = null;
        c.startForegroundService(new Intent(c, LiveTranscribeService.class).setAction(ACTION_START).putExtra("subject", subject));
    }

    static void togglePause() { if (instance != null) instance.toggle(); }
    static void markImportant() { if (instance != null) instance.mark(); }

    /** Stops recording and saves the lesson. Returns its ID, or null if nothing was transcribed. */
    static String finish(Context c) {
        LiveTranscribeService s = instance;
        if (s == null) return null;
        if (!s.paused) s.elapsedMs += SystemClock.elapsedRealtime() - s.resumedAt;
        s.paused = true;
        s.stopRecognition();
        s.commitPartial();
        String text = s.transcript.toString().trim();
        String id = null;
        if (!text.replace(MARK, "").trim().isEmpty()) {
            Store.Lesson l = Store.create(c, null, text, (int) (s.elapsedMs / 1000), s.subject, "lesson");
            Store.addCost(c, l.id, s.cost);
            id = l.id;
        }
        Draft.delete(c);
        s.shutdown();
        return id;
    }

    static void discard(Context c) {
        LiveTranscribeService s = instance;
        if (s == null) return;
        s.stopRecognition();
        Draft.delete(c);
        s.shutdown();
    }

    // ---- service ----

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_TOGGLE.equals(action) || ACTION_MARK.equals(action)) {
            if (instance == this) {
                if (ACTION_TOGGLE.equals(action)) toggle();
                else mark();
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
        startedAt = System.currentTimeMillis();
        resumedAt = SystemClock.elapsedRealtime();
        status = "Listening…";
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
        PowerManager pm = getSystemService(PowerManager.class);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LessonNotes:recording");
        wakeLock.acquire(6 * 60 * 60 * 1000L);
        setMuted(true);
        handler.postDelayed(autosave, 5000);
        startListening();
        notifyListener();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (!closed && instance == this) {
            // Stopped by the system: keep what was heard so the next launch can recover it.
            commitPartial();
            saveDraft();
        }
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
        handler.removeCallbacksAndMessages(null);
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

    private void toggle() {
        if (paused) {
            paused = false;
            resumedAt = SystemClock.elapsedRealtime();
            failures = 0;
            status = "Listening…";
            setMuted(true);
            startListening();
        } else {
            elapsedMs += SystemClock.elapsedRealtime() - resumedAt;
            paused = true;
            stopRecognition();
            commitPartial();
            setMuted(false);
            status = "Paused";
            dirty = true;
        }
        updateNotification();
        notifyListener();
    }

    private void mark() {
        commitPartial();
        append(MARK);
        dirty = true;
        Toast.makeText(this, "Marked as important", Toast.LENGTH_SHORT).show();
        notifyListener();
    }

    private void notifyListener() {
        if (listener != null) listener.run();
    }

    private void saveDraft() {
        String text = transcript.toString() + (partial.isEmpty() ? "" : " " + partial);
        Draft.save(this, text, elapsedMs(), startedAt, subject, cost);
        dirty = false;
    }

    // ---- notification ----

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, RecordActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mic)
                .setColor(getColor(R.color.accent))
                .setContentTitle(paused ? "Recording paused" : "Recording")
                .setContentText(notificationText())
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, paused ? R.drawable.ic_mic : R.drawable.ic_pause),
                        paused ? "Resume" : "Pause", service(ACTION_TOGGLE, 1)).build())
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_mic),
                        "★ Mark important", service(ACTION_MARK, 2)).build());
        if (!paused) b.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - elapsedMs());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    private String notificationText() {
        if (paused) return "Tap to return to Lesson Notes";
        if (!"Listening…".equals(status)) return status;
        String t = transcript.toString().replace(MARK, "★").trim();
        if (t.isEmpty()) return "Listening… Tap to return to Lesson Notes";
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
    }

    // ---- recogniser loop ----

    private void startListening() {
        if (paused || closed) return;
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

    /** The recogniser beeps every time it restarts; silence media volume while recording. */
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

    private void commitPartial() {
        append(partial);
        partial = "";
    }

    private void append(String text) {
        if (text.isEmpty()) return;
        if (transcript.length() > 0) transcript.append(' ');
        transcript.append(text);
        dirty = true;
    }

    @Override
    public void onResults(Bundle results) {
        if (paused || closed) return;
        partial = "";
        append(first(results));
        failures = 0;
        status = "Listening…";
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
    public void onError(int error) {
        if (paused || closed) return;
        commitPartial();
        long backoff = ++failures > 10 ? 3000 : 0;
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                failures = 0;
                setStatus("Listening…");
                restart(50, false);
                break;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                setStatus("Android blocked the microphone. Open Lesson Notes to continue.");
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
    @Override public void onRmsChanged(float rmsdB) {}
    @Override public void onBufferReceived(byte[] buffer) {}
    @Override public void onEndOfSpeech() {}
    @Override public void onEvent(int eventType, Bundle params) {}
}
