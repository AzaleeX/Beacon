package org.pnx.beacon.proxy.network;

import io.netty.channel.EventLoopGroup;
import io.netty.util.concurrent.EventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Watches the network threads. Every thread carries the packets of many players: one stuck in a slow call
 * (a plugin doing I/O, a lock) freezes all of them at once, which looks like lag nobody can explain.
 * <p>
 * Each event loop records a heartbeat a few times a second; a separate thread, not an event loop and not
 * the scheduler, notices a heartbeat that stopped and logs the stuck thread's stack, which names the code
 * at fault. The worst delay is kept for the metrics.
 */
public final class LoopWatchdog {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final long BEAT_MILLIS = 250;
    /** A loop silent for this long is reported as stuck. */
    static final long STALL_MILLIS = 2_000;

    private static final class Beat {
        final EventExecutor loop;
        volatile long last = System.nanoTime();
        volatile Thread thread;
        volatile boolean reported;
        ScheduledFuture<?> task;

        Beat(EventExecutor loop) {
            this.loop = loop;
        }
    }

    private final List<Beat> beats = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final AtomicLong stalls = new AtomicLong();
    private final AtomicLong worstLagMillis = new AtomicLong();
    private volatile boolean running;
    private Thread monitor;

    public void start(EventLoopGroup group) {
        running = true;
        watch(group);
        monitor = Thread.ofPlatform().daemon().name("beacon-watchdog").start(this::watch);
    }

    /** Also watches the threads of {@code group} (the Beacon link's, for one). */
    public void watch(EventLoopGroup group) {
        for (EventExecutor loop : group) {
            Beat beat = new Beat(loop);
            beats.add(beat);
            beat.task = loop.scheduleAtFixedRate(() -> {
                beat.thread = Thread.currentThread();
                beat.last = System.nanoTime();
            }, 0, BEAT_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    public void stop() {
        running = false;
        beats.forEach(beat -> {
            if (beat.task != null) {
                beat.task.cancel(false);
            }
        });
        if (monitor != null) {
            monitor.interrupt();
        }
    }

    /** Network threads found stuck since startup. */
    public long stalls() {
        return stalls.get();
    }

    /** The longest a network thread went without running its heartbeat, beyond its period, since the last read. */
    public long takeWorstLagMillis() {
        return worstLagMillis.getAndSet(0);
    }

    /** The current delay of the slowest network thread, in milliseconds. */
    public long currentLagMillis() {
        long now = System.nanoTime();
        long worst = 0;
        for (Beat beat : beats) {
            worst = Math.max(worst, lag(now, beat));
        }
        return worst;
    }

    private static long lag(long now, Beat beat) {
        return Math.max(0, TimeUnit.NANOSECONDS.toMillis(now - beat.last) - BEAT_MILLIS);
    }

    private void watch() {
        while (running) {
            try {
                Thread.sleep(BEAT_MILLIS);
            } catch (InterruptedException e) {
                return;
            }
            long now = System.nanoTime();
            for (Beat beat : beats) {
                if (beat.loop.isShuttingDown()) {
                    continue;
                }
                long lag = lag(now, beat);
                worstLagMillis.accumulateAndGet(lag, Math::max);
                if (lag >= STALL_MILLIS && !beat.reported) {
                    beat.reported = true;
                    stalls.incrementAndGet();
                    report(beat, lag);
                } else if (lag < STALL_MILLIS && beat.reported) {
                    beat.reported = false;
                    LOGGER.info("Network thread {} is running again", name(beat));
                }
            }
        }
    }

    private static void report(Beat beat, long lag) {
        Thread thread = beat.thread;
        StringBuilder stack = new StringBuilder();
        if (thread != null) {
            for (StackTraceElement frame : thread.getStackTrace()) {
                stack.append("\n    at ").append(frame);
            }
        }
        LOGGER.warn("Network thread {} has been stuck for {} ms: everything it carries (players, links) is frozen. It is in:{}",
                name(beat), lag, stack.isEmpty() ? " (unknown)" : stack);
    }

    private static String name(Beat beat) {
        Thread thread = beat.thread;
        return thread == null ? beat.loop.toString() : thread.getName();
    }
}
