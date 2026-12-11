package org.pnx.beacon.proxy.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogLimiterTest {

    @Test
    void countsWhatItDropsAndOpensAgainNextMinute() {
        LogLimiter limiter = new LogLimiter(2);
        long now = System.nanoTime();
        assertTrue(limiter.allow(now));
        assertTrue(limiter.allow(now));
        assertFalse(limiter.allow(now));
        assertFalse(limiter.allow(now));
        assertEquals(2, limiter.suppressedSince());
        assertEquals(0, limiter.suppressedSince());
        assertTrue(limiter.allow(now + 61_000_000_000L));
    }
}
