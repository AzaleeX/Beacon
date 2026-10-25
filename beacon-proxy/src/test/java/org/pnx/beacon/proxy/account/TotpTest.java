package org.pnx.beacon.proxy.account;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TotpTest {

    /** The SHA-1 key of RFC 6238, appendix B. */
    private static final byte[] RFC_KEY = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void rfc6238Vectors() {
        assertEquals("94287082", Totp.code(RFC_KEY, 59 / 30, 8));
        assertEquals("07081804", Totp.code(RFC_KEY, 1111111109L / 30, 8));
        assertEquals("14050471", Totp.code(RFC_KEY, 1111111111L / 30, 8));
        assertEquals("89005924", Totp.code(RFC_KEY, 1234567890L / 30, 8));
        assertEquals("69279037", Totp.code(RFC_KEY, 2000000000L / 30, 8));
    }

    @Test
    void codesAreAcceptedWithAStepOfDrift() {
        String secret = Totp.base32(RFC_KEY);
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", secret);
        assertArrayEquals(RFC_KEY, Totp.base32Decode(secret.toLowerCase()));

        long now = 1_700_000_000_000L;
        String code = Totp.code(secret, now);
        assertTrue(Totp.verify(secret, code, now));
        assertTrue(Totp.verify(secret, code, now + 30_000), "the next step still accepts it");
        assertFalse(Totp.verify(secret, code, now + 95_000), "but not much later");
        assertFalse(Totp.verify(secret, "12345", now));
        assertFalse(Totp.verify(secret, "abcdef", now));
        assertEquals(32, Totp.newSecret().length());
        assertTrue(Totp.uri(secret, "Steve", "Beacon").startsWith("otpauth://totp/Beacon%3ASteve?secret=" + secret));
    }
}
