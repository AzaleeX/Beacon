package org.pnx.beacon.proxy.session;

import io.netty.channel.EventLoop;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Stops reading one side of a relay while the other side cannot take more. Without it a server sending
 * faster than the player's connection drains (a world download on a slow link) makes Beacon queue
 * everything in memory; paused, the server's own TCP/RakNet window slows it down instead.
 * <p>
 * Reading always resumes after {@link #SAFETY_MILLIS} even if the writability event never comes back: a
 * transport that misreports writability must never freeze a player. Event loop of the player only.
 */
final class Backpressure {

    interface Readable {
        void setReading(boolean reading);
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(Backpressure.class);
    static final long SAFETY_MILLIS = 2_000;
    private static final AtomicLong PAUSES = new AtomicLong();

    private final EventLoop loop;
    private final String description;
    private final Supplier<? extends Readable> source;
    private Readable paused;
    private ScheduledFuture<?> safety;

    /**
     * @param source the side to stop reading, looked up when the other side fills up (it changes on a switch)
     */
    Backpressure(EventLoop loop, String description, Supplier<? extends Readable> source) {
        this.loop = loop;
        this.description = description;
        this.source = source;
    }

    /** Times a relay paused a side since startup, for the metrics. */
    static long pauses() {
        return PAUSES.get();
    }

    /** The receiving side's writability changed. */
    void onWritabilityChanged(boolean writable) {
        if (writable) {
            resume();
            return;
        }
        if (paused != null) {
            return;
        }
        Readable target = source.get();
        if (target == null) {
            return;
        }
        paused = target;
        PAUSES.incrementAndGet();
        target.setReading(false);
        safety = loop.schedule(() -> {
            if (paused != null) {
                LOGGER.debug("{}: still not writable after {} ms, reading again", description, SAFETY_MILLIS);
                resume();
            }
        }, SAFETY_MILLIS, TimeUnit.MILLISECONDS);
    }

    boolean isPaused() {
        return paused != null;
    }

    void resume() {
        if (safety != null) {
            safety.cancel(false);
            safety = null;
        }
        Readable target = paused;
        paused = null;
        if (target != null) {
            target.setReading(true);
        }
    }
}
