package com.lessonnotes.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

import java.io.File;

/**
 * Records the lesson to an audio file. Runs as a foreground service so recording
 * continues with the screen off or while another app is open.
 */
public class RecordService extends Service {
    private static final String CHANNEL = "recording";
    private static RecordService instance;

    private MediaRecorder recorder;
    private File file;
    private boolean paused;
    private long elapsedMs;
    private long resumedAt;

    /** True while a recording exists, whether running or paused. */
    static boolean isActive() { return instance != null && instance.recorder != null; }
    static boolean isPaused() { return isActive() && instance.paused; }
    static long elapsedMs() {
        if (!isActive()) return 0;
        RecordService s = instance;
        return s.elapsedMs + (s.paused ? 0 : SystemClock.elapsedRealtime() - s.resumedAt);
    }

    static void start(Context c) {
        c.startForegroundService(new Intent(c, RecordService.class));
    }

    static void setPaused(boolean pause) {
        RecordService s = instance;
        if (s == null || s.recorder == null || s.paused == pause) return;
        try {
            if (pause) {
                s.recorder.pause();
                s.elapsedMs += SystemClock.elapsedRealtime() - s.resumedAt;
            } else {
                s.recorder.resume();
                s.resumedAt = SystemClock.elapsedRealtime();
            }
            s.paused = pause;
            s.getSystemService(NotificationManager.class).notify(1, s.notification());
        } catch (RuntimeException ignored) {
        }
    }

    /** Stops recording. Returns the audio file, or null if nothing usable was recorded. */
    static File finish() {
        RecordService s = instance;
        if (s == null) return null;
        File f = s.release() ? s.file : null;
        s.stopForeground(STOP_FOREGROUND_REMOVE);
        s.stopSelf();
        return f;
    }

    static void discard() {
        RecordService s = instance;
        if (s == null) return;
        s.release();
        if (s.file != null) s.file.delete();
        s.stopForeground(STOP_FOREGROUND_REMOVE);
        s.stopSelf();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW));
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(1, notification());
            }
            if (recorder == null) begin();
        } catch (Exception e) {
            release();
            if (file != null) file.delete();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void begin() throws Exception {
        File dir = new File(getFilesDir(), "audio");
        dir.mkdirs();
        file = new File(dir, System.currentTimeMillis() + ".m4a");
        MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            // Speech-quality mono keeps an hour of audio to roughly 15 MB.
            r.setAudioChannels(1);
            r.setAudioSamplingRate(16000);
            r.setAudioEncodingBitRate(32000);
            r.setOutputFile(file.getAbsolutePath());
            r.prepare();
            r.start();
        } catch (Exception e) {
            r.release();
            throw e;
        }
        recorder = r;
        paused = false;
        elapsedMs = 0;
        resumedAt = SystemClock.elapsedRealtime();
    }

    /** Stops the recorder. Returns true if the file was finalised properly. */
    private boolean release() {
        if (recorder == null) return false;
        boolean ok = true;
        if (!paused) elapsedMs += SystemClock.elapsedRealtime() - resumedAt;
        try {
            recorder.stop();
        } catch (RuntimeException e) {
            ok = false; // stop() throws when almost nothing was recorded
        }
        recorder.release();
        recorder = null;
        lastDurationSec = (int) (elapsedMs / 1000);
        return ok && file != null && file.length() > 0;
    }

    /** Length of the most recently finished recording. */
    static int lastDurationSec;

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, RecordActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(paused ? "Lesson recording paused" : "Recording lesson")
                .setContentText("Tap to return to Lesson Notes")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        // If the system stops the service mid-recording, keep what was recorded as a lesson.
        if (recorder != null && release()) Store.create(this, "", file.getAbsolutePath(), lastDurationSec);
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
