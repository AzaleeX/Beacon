package org.pnx.beacon.proxy.scheduler;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchedulerImplTest {

    @Test
    void shutdownWaitsForARunInProgress() throws Exception {
        SchedulerImpl scheduler = new SchedulerImpl(Executors.newVirtualThreadPerTaskExecutor());
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        scheduler.repeat(null, () -> {
            started.countDown();
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            finished.set(true);
        }, Duration.ZERO, Duration.ofSeconds(10));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertTrue(scheduler.shutdown(Duration.ofSeconds(5)));
        // The save that was running when the proxy stopped completed before the final one starts.
        assertTrue(finished.get());
    }

    @Test
    void shutdownGivesUpOnATaskThatNeverEnds() throws Exception {
        SchedulerImpl scheduler = new SchedulerImpl(Executors.newVirtualThreadPerTaskExecutor());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        scheduler.runAsync(null, () -> {
            started.countDown();
            try {
                never.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        long start = System.nanoTime();
        assertFalse(scheduler.shutdown(Duration.ofMillis(200)));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3));
        never.countDown();
    }

    @Test
    void nothingRunsAfterShutdown() throws Exception {
        SchedulerImpl scheduler = new SchedulerImpl(Executors.newVirtualThreadPerTaskExecutor());
        AtomicInteger runs = new AtomicInteger();
        scheduler.repeat(null, runs::incrementAndGet, Duration.ofMillis(100), Duration.ofMillis(20));
        scheduler.shutdown(Duration.ofSeconds(1));
        int after = runs.get();
        Thread.sleep(200);
        assertEquals(after, runs.get());
    }

    @Test
    void aRefusedRunDoesNotEndTheRepetition() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean refuse = new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        java.util.concurrent.ExecutorService workers = new java.util.concurrent.AbstractExecutorService() {
            public void execute(Runnable command) {
                if (refuse.getAndSet(false)) {
                    throw new java.util.concurrent.RejectedExecutionException("busy");
                }
                pool.execute(command);
            }
            public void shutdown() { pool.shutdown(); }
            public java.util.List<Runnable> shutdownNow() { return pool.shutdownNow(); }
            public boolean isShutdown() { return pool.isShutdown(); }
            public boolean isTerminated() { return pool.isTerminated(); }
            public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) throws InterruptedException {
                return pool.awaitTermination(timeout, unit);
            }
        };
        SchedulerImpl scheduler = new SchedulerImpl(workers);
        java.util.concurrent.CountDownLatch ran = new java.util.concurrent.CountDownLatch(2);
        scheduler.repeat(null, ran::countDown, java.time.Duration.ZERO, java.time.Duration.ofMillis(10));
        org.junit.jupiter.api.Assertions.assertTrue(ran.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "the runs after the refused one still happen");
        scheduler.shutdown();
        pool.shutdown();
    }
}
