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
}
