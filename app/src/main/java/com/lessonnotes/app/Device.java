package com.lessonnotes.app;

import android.app.ActivityManager;
import android.content.Context;
import android.os.StatFs;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** What this phone can handle: memory, fast CPU cores and free storage. */
final class Device {
    private static int bigCores = -1;

    private Device() {}

    static long totalRamMb(Context c) {
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(mi);
        return mi.totalMem / (1024 * 1024);
    }

    static long availRamMb(Context c) {
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(mi);
        return mi.availMem / (1024 * 1024);
    }

    static long freeStorageMb(Context c) {
        try {
            return new StatFs(c.getFilesDir().getPath()).getAvailableBytes() / (1024 * 1024);
        } catch (RuntimeException e) {
            return Long.MAX_VALUE;
        }
    }

    /** Cores running at least 70% of the fastest core's speed (phones mix fast and slow cores). */
    static synchronized int bigCores() {
        if (bigCores > 0) return bigCores;
        int n = Runtime.getRuntime().availableProcessors();
        long[] freq = new long[n];
        long max = 0;
        for (int i = 0; i < n; i++) {
            try {
                File f = new File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq");
                freq[i] = Long.parseLong(new String(Files.readAllBytes(f.toPath()), StandardCharsets.US_ASCII).trim());
                max = Math.max(max, freq[i]);
            } catch (Exception ignored) {
            }
        }
        int big = 0;
        if (max > 0) for (long f : freq) if (f >= max * 0.7) big++;
        bigCores = big > 0 ? big : Math.max(1, n / 2);
        return bigCores;
    }

    /** Threads for Whisper: the fast cores, at most 4 (more threads don't help on phones). */
    static int whisperThreads() {
        return Math.max(2, Math.min(4, bigCores()));
    }

    /** The Small model needs a phone with plenty of memory and fast cores; otherwise Base. */
    static String recommendedModel(Context c) {
        return totalRamMb(c) >= 6000 && Runtime.getRuntime().availableProcessors() >= 8 ? "small" : "base";
    }

    /** Rough memory Whisper needs while running, in MB. */
    static int modelRamMb(String size) {
        return "small".equals(size) ? 600 : 260;
    }
}
