package com.lessonnotes.app;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Background work and posting back to the main thread. */
final class Bg {
    private static final ExecutorService EXEC = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Bg() {}

    static void run(Runnable r) { EXEC.execute(r); }
    static void ui(Runnable r) { MAIN.post(r); }
}
