package com.nextvo.zenitsu.util;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A tiny main-thread/IO-thread helper.
 *
 * The app has no coroutine or Rx dependency; every network call runs on a small pool and
 * its result is delivered on the main thread. Callbacks check {@code isFinishing()} or
 * compare a request id before touching views, so a late response after a screen closed is
 * harmless.
 */
public final class Async {
    public interface Io<T> {
        T run() throws Exception;
    }

    public interface Result<T> {
        void onSuccess(T value);
        void onError(Exception error);
    }

    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Async() {}

    public static <T> void io(Io<T> work, Result<T> result) {
        POOL.execute(() -> {
            try {
                T value = work.run();
                MAIN.post(() -> result.onSuccess(value));
            } catch (Exception e) {
                MAIN.post(() -> result.onError(e));
            }
        });
    }

    public static void main(Runnable action) {
        MAIN.post(action);
    }

    public static void run(Runnable action) {
        POOL.execute(action);
    }
}
