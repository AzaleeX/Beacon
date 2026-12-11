package org.pnx.beacon.proxy.session;

import io.netty.channel.DefaultEventLoop;
import io.netty.channel.EventLoop;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackpressureTest {

    private final EventLoop loop = new DefaultEventLoop();

    @AfterEach
    void stop() {
        loop.shutdownGracefully(0, 1, TimeUnit.SECONDS);
    }

    @Test
    void pausesOnceAndResumesWhenWritableAgain() throws Exception {
        List<Boolean> calls = new ArrayList<>();
        Backpressure pressure = new Backpressure(loop, "test", () -> calls::add);
        loop.submit(() -> {
            pressure.onWritabilityChanged(false);
            pressure.onWritabilityChanged(false);
            assertTrue(pressure.isPaused());
            pressure.onWritabilityChanged(true);
            assertFalse(pressure.isPaused());
        }).get(5, TimeUnit.SECONDS);
        assertEquals(List.of(false, true), calls);
    }

    @Test
    void readingResumesEvenIfWritabilityNeverComesBack() throws Exception {
        List<Boolean> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
        Backpressure pressure = new Backpressure(loop, "test", () -> calls::add);
        loop.submit(() -> pressure.onWritabilityChanged(false)).get(5, TimeUnit.SECONDS);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Backpressure.SAFETY_MILLIS + 3000);
        while (calls.size() < 2 && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertEquals(List.of(false, true), calls);
    }

    @Test
    void nothingToPauseIsFine() throws Exception {
        Backpressure pressure = new Backpressure(loop, "test", () -> null);
        loop.submit(() -> {
            pressure.onWritabilityChanged(false);
            assertFalse(pressure.isPaused());
        }).get(5, TimeUnit.SECONDS);
    }
}
