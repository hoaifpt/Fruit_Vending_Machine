package com.fruitmachine.backend.realtime.service;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

/** The channel's own threads: one timer, and a virtual thread per blocking send or close. After {@link #close} work is silently dropped. */
@Slf4j
public class RealtimeWorkers implements AutoCloseable {
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("realtime-timer").factory());
    private final ExecutorService blocking = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("realtime-send-", 0).factory());

    public void run(Runnable task) {
        try {
            blocking.execute(guarded(task));
        } catch (RejectedExecutionException ex) {
            log.debug("Realtime task dropped: shutting down");
        }
    }

    public void later(Duration delay, Runnable task) {
        try {
            timer.schedule(guarded(task), delay.toNanos(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException ex) {
            log.debug("Realtime task dropped: shutting down");
        }
    }

    public void every(Duration period, Runnable task) {
        timer.scheduleWithFixedDelay(guarded(task), period.toNanos(), period.toNanos(), TimeUnit.NANOSECONDS);
    }

    /** An exception would cancel a repeated task. */
    private static Runnable guarded(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException ex) {
                log.warn("Realtime task failed: {}", ex.getClass().getSimpleName());
            }
        };
    }

    @Override
    public void close() {
        timer.shutdownNow();
        blocking.shutdown();
        try {
            // Let the closing frames of a shutdown leave.
            if (!blocking.awaitTermination(2, TimeUnit.SECONDS)) blocking.shutdownNow();
        } catch (InterruptedException ex) {
            blocking.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
