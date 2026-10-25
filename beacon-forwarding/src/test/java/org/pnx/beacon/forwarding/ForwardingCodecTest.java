package org.pnx.beacon.forwarding;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ForwardingCodecTest {

    private static final byte[] SECRET = "s3cret".getBytes(StandardCharsets.UTF_8);
    private static final long NOW = 1_800_000_000_000L;
    private static final ForwardingData DATA = new ForwardingData("Steve Two", "2535400000000000",
            UUID.randomUUID(), "2001:db8::1", 51234, "ABC&=DEF", true, NOW);

    @Test
    void roundTrip() throws Exception {
        String token = ForwardingCodec.encode(DATA, SECRET);
        assertEquals(DATA, ForwardingCodec.decode(token, SECRET, Duration.ofSeconds(30), NOW + 1000));
    }

    @Test
    void rejectsWrongSecret() {
        String token = ForwardingCodec.encode(DATA, SECRET);
        assertThrows(ForwardingException.class, () ->
                ForwardingCodec.decode(token, "other".getBytes(StandardCharsets.UTF_8), Duration.ofSeconds(30), NOW));
    }

    @Test
    void rejectsTamperedPayload() {
        String token = ForwardingCodec.encode(DATA, SECRET);
        String other = ForwardingCodec.encode(new ForwardingData("Admin", "1", DATA.uuid(), "1.1.1.1", 1, "",
                true, NOW), SECRET);
        String forged = other.substring(0, other.lastIndexOf('.')) + token.substring(token.lastIndexOf('.'));
        assertThrows(ForwardingException.class, () ->
                ForwardingCodec.decode(forged, SECRET, Duration.ofSeconds(30), NOW));
    }

    @Test
    void rejectsExpiredAndFutureTokens() {
        String token = ForwardingCodec.encode(DATA, SECRET);
        assertThrows(ForwardingException.class, () ->
                ForwardingCodec.decode(token, SECRET, Duration.ofSeconds(30), NOW + 31_000));
        assertThrows(ForwardingException.class, () ->
                ForwardingCodec.decode(token, SECRET, Duration.ofSeconds(30), NOW - 10_000));
    }

    @Test
    void rejectsGarbage() {
        for (String garbage : new String[]{null, "", "v1", "v1.abc", "v2.a.b", "v1.!!.??"}) {
            assertThrows(ForwardingException.class, () ->
                    ForwardingCodec.decode(garbage, SECRET, Duration.ofSeconds(30), NOW));
        }
    }
}
