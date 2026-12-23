// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

// Runs slow work, such as file access through the Storage Access Framework,
// off the main thread, one task after another, and shows a progress bar
// while any task is running.
final class BackgroundRunner {
    private static final String TAG = LogTags.CDRIVE;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LinearProgressIndicator progress;
    private final AtomicInteger inFlight = new AtomicInteger(0);
    private volatile boolean destroyed = false;

    BackgroundRunner(LinearProgressIndicator progress) {
        this.progress = progress;
    }

    void run(Runnable task) {
        run(() -> {
            task.run();
            return null;
        }, null);
    }

    // Runs the task, then passes its result to the optional follow-up on the
    // main thread; the result is null if the task failed. No-ops after shutdown().
    <T> void run(Supplier<T> task, Consumer<T> then) {
        if (destroyed || worker.isShutdown()) {
            return;
        }
        if (inFlight.incrementAndGet() == 1) {
            setProgressVisible(true);
        }
        try {
            worker.execute(() -> {
                if (destroyed) {
                    return;
                }
                T result = null;
                try {
                    result = task.get();
                } catch (Exception e) {
                    Log.e(TAG, "Background task failed", e);
                }
                final T finalResult = result;
                mainHandler.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    if (inFlight.decrementAndGet() <= 0) {
                        inFlight.set(0);
                        if (progress != null) {
                            progress.hide();
                        }
                    }
                    if (then != null) {
                        then.accept(finalResult);
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            if (inFlight.decrementAndGet() <= 0) {
                inFlight.set(0);
                setProgressVisible(false);
            }
        }
    }

    private void setProgressVisible(boolean visible) {
        if (progress == null || destroyed) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (visible) {
                progress.show();
            } else {
                progress.hide();
            }
        } else {
            mainHandler.post(() -> {
                if (destroyed) {
                    return;
                }
                if (visible) {
                    progress.show();
                } else {
                    progress.hide();
                }
            });
        }
    }

    // Call when the activity is destroyed
    void shutdown() {
        destroyed = true;
        inFlight.set(0);
        mainHandler.removeCallbacksAndMessages(null);
        worker.shutdown();
    }
}
