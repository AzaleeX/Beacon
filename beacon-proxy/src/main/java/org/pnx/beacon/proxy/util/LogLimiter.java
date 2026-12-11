package org.pnx.beacon.proxy.util;

import org.slf4j.Logger;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lets a log line through a limited number of times a minute. Lines caused by remote peers (a bad packet, a
 * rejected login) would otherwise fill the disk during an attack; past the limit they are counted, and the
 * count is logged with the next line let through.
 */
public final class LogLimiter {

    private static final long WINDOW_NANOS = 60_000_000_000L;

    private final int perMinute;
    private final AtomicLong windowStart = new AtomicLong(System.nanoTime());
    private final AtomicInteger inWindow = new AtomicInteger();
    private final AtomicInteger suppressed = new AtomicInteger();

    public LogLimiter(int perMinute) {
        this.perMinute = perMinute;
    }

    /**
     * Whether a line may be logged now. Call {@link #suppressedSince()} right after a {@code true} to report
     * the lines dropped before it.
     */
    public boolean allow() {
        return allow(System.nanoTime());
    }

    boolean allow(long now) {
        long start = windowStart.get();
        if (now - start >= WINDOW_NANOS && windowStart.compareAndSet(start, now)) {
            inWindow.set(0);
        }
        if (inWindow.incrementAndGet() <= perMinute) {
            return true;
        }
        suppressed.incrementAndGet();
        return false;
    }

    /** Lines dropped since the last call; 0 when none. */
    public int suppressedSince() {
        return suppressed.getAndSet(0);
    }

    /** Logs at WARN when allowed, adding how many similar lines were dropped. No throwable argument. */
    public void warn(Logger logger, String format, Object... arguments) {
        if (allow()) {
            int dropped = suppressedSince();
            logger.warn(format(format, dropped), arguments(arguments, dropped));
        }
    }

    /** Logs at INFO when allowed, adding how many similar lines were dropped. No throwable argument. */
    public void info(Logger logger, String format, Object... arguments) {
        if (allow()) {
            int dropped = suppressedSince();
            logger.info(format(format, dropped), arguments(arguments, dropped));
        }
    }

    private static String format(String format, int dropped) {
        return dropped == 0 ? format : format + " ({} similar lines hidden)";
    }

    private static Object[] arguments(Object[] arguments, int dropped) {
        if (dropped == 0) {
            return arguments;
        }
        Object[] extended = java.util.Arrays.copyOf(arguments, arguments.length + 1);
        extended[arguments.length] = dropped;
        return extended;
    }
}
