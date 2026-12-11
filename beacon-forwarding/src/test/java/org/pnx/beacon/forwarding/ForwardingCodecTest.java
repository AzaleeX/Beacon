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
    void switchingRoundTripsAndOnlyAppearsWhenSet() throws Exception {
        ForwardingData switching = new ForwardingData(DATA.name(), DATA.xuid(), DATA.uuid(), DATA.address(),
                DATA.port(), DATA.minecraftId(), DATA.online(), DATA.issuedAt(), true);
        String token = ForwardingCodec.encode(switching, SECRET);
        assertEquals(switching, ForwardingCodec.decode(token, SECRET, Duration.ofSeconds(30), NOW + 1000));
        // A join token stays exactly what older backends know.
        String payload = new String(java.util.Base64.getUrlDecoder().decode(
                ForwardingCodec.encode(DATA, SECRET).split("\\.")[1]), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(false, payload.contains("sw="));
        assertEquals(false, ForwardingCodec.decode(ForwardingCodec.encode(DATA, SECRET), SECRET,
                Duration.ofSeconds(30), NOW + 1000).switching());
    }

    @Test
    void previousServerRoundTripsWhenSwitching() throws Exception {
        ForwardingData from = new ForwardingData(DATA.name(), DATA.xuid(), DATA.uuid(), DATA.address(),
                DATA.port(), DATA.minecraftId(), DATA.online(), DATA.issuedAt(), true, "lobby");
        ForwardingData decoded = ForwardingCodec.decode(ForwardingCodec.encode(from, SECRET), SECRET,
                Duration.ofSeconds(30), NOW + 1000);
        assertEquals("lobby", decoded.fromServer());
        assertEquals("", ForwardingCodec.decode(ForwardingCodec.encode(DATA, SECRET), SECRET,
                Duration.ofSeconds(30), NOW + 1000).fromServer());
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
