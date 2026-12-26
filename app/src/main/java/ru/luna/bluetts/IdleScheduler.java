package ru.luna.bluetts;

import android.os.SystemClock;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

interface IdleScheduler {
    long now();
    Runnable schedule(long delayMs, Runnable task);

    final class Worker implements IdleScheduler {
        private final ScheduledThreadPoolExecutor queue = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "BlueVoice-idle");
            t.setDaemon(true);
            return t;
        });

        Worker() { queue.setRemoveOnCancelPolicy(true); }
        public long now() { return SystemClock.elapsedRealtime(); }
        public Runnable schedule(long delayMs, Runnable task) {
            java.util.concurrent.Future<?> future = queue.schedule(task, delayMs, TimeUnit.MILLISECONDS);
            return () -> future.cancel(false);
        }
    }
}
