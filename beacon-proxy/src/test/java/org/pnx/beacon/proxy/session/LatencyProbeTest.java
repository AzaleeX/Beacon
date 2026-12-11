package org.pnx.beacon.proxy.session;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LatencyProbeTest {

    @Test
    void recognisesTheScaledEchoOfAProbe() {
        long probe = 3_646_652_673L;
        assertTrue(ProxiedPlayer.isProbeAnswer(probe, probe));
        assertTrue(ProxiedPlayer.isProbeAnswer(probe * 1000, probe));
        assertTrue(ProxiedPlayer.isProbeAnswer(3_646_652_673_000_000L, probe));
        assertFalse(ProxiedPlayer.isProbeAnswer(System.currentTimeMillis(), probe));
        assertFalse(ProxiedPlayer.isProbeAnswer(probe + 1, probe));
    }
}
