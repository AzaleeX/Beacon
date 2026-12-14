package org.pnx.beacon.proxy.util;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DurationsTest {

    @Test
    void parsesShortAndCombinedDurations() {
        assertEquals(Optional.of(Duration.ofMinutes(30)), Durations.parse("30m"));
        assertEquals(Optional.of(Duration.ofMinutes(90)), Durations.parse("1h30m"));
        assertTrue(Durations.parse("0m").isEmpty());
        assertTrue(Durations.parse("30minutes").isEmpty());
    }

    @Test
    void aMistypedDurationIsToldApartFromTheStartOfAReason() {
        assertTrue(Durations.looksLikeDuration("30minutes"));
        assertTrue(Durations.looksLikeDuration("0m"));
        assertTrue(Durations.looksLikeDuration("1hour"));
        assertFalse(Durations.looksLikeDuration("spamming"));
        assertFalse(Durations.looksLikeDuration(""));
        assertFalse(Durations.looksLikeDuration(null));
    }
}
