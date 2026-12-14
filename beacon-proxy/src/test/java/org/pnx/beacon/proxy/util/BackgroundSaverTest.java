package org.pnx.beacon.proxy.util;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackgroundSaverTest {

    @Test
    void requestsWhileQueuedAreMergedAndTheLastStateIsSaved() throws Exception {
        AtomicInteger state = new AtomicInteger();
        AtomicInteger saved = new AtomicInteger(-1);
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BackgroundSaver saver = new BackgroundSaver("test-save", () -> {
            runs.incrementAndGet();
            firstStarted.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            saved.set(state.get());
        });
        saver.request();
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
        // While the first save runs, many changes: they make one more save, not a hundred.
        for (int i = 1; i <= 100; i++) {
            state.set(i);
            saver.request();
        }
        release.countDown();
        saver.close();
        assertEquals(100, saved.get());
        assertTrue(runs.get() <= 2, "runs: " + runs.get());
    }

    @Test
    void aRequestAfterCloseSavesOnTheCallersThread() {
        AtomicInteger runs = new AtomicInteger();
        BackgroundSaver saver = new BackgroundSaver("test-save", runs::incrementAndGet);
        saver.close();
        saver.request();
        assertEquals(1, runs.get());
    }

    @Test
    void aFailedSaveDoesNotStopTheNextOnes() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch second = new CountDownLatch(1);
        BackgroundSaver saver = new BackgroundSaver("failing-save", () -> {
            if (runs.incrementAndGet() == 1) {
                throw new IllegalStateException("disk full");
            }
            second.countDown();
        });
        saver.request();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (runs.get() < 1 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        saver.request();
        assertTrue(second.await(5, TimeUnit.SECONDS), "the saver still saves after a failure");
        saver.close();
        saver.request(); // closed: saves on the caller, and a failure there is not thrown either
        assertEquals(3, runs.get());
    }
}
