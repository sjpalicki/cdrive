// SPDX-FileCopyrightText:  2026-2026 The DOSBox Staging Team
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

// Runs slow work, such as file access through the Storage Access Framework,
// off the main thread, one task after another, and shows a progress bar
// while a task runs
final class BackgroundRunner {
    private static final String TAG = LogTags.DOSBOX;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LinearProgressIndicator progress;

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
    // main thread; the result is null if the task failed
    <T> void run(Supplier<T> task, Consumer<T> then) {
        progress.show();
        worker.execute(() -> {
            T result = null;
            try {
                result = task.get();
            } catch (Exception e) {
                Log.e(TAG, "Background task failed", e);
            }
            final T finalResult = result;
            mainHandler.post(() -> {
                progress.hide();
                if (then != null) {
                    then.accept(finalResult);
                }
            });
        });
    }

    // Call when the activity is destroyed
    void shutdown() {
        worker.shutdown();
    }
}
