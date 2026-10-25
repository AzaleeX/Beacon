package org.pnx.beacon.forwarding;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Challenge-response of the Beacon link, the TCP channel between the proxy and each server's Beacon-PNX
 * plugin. The proxy sends a random nonce; the server answers with an HMAC of it, keyed with the forwarding
 * secret both sides already share. The secret itself never crosses the network and an answer cannot be
 * replayed on another connection.
 */
public final class LinkAuth {

    /** Version of the link protocol. */
    public static final int VERSION = 1;

    private static final SecureRandom RANDOM = new SecureRandom();

    private LinkAuth() {
    }

    public static String newNonce() {
        byte[] nonce = new byte[24];
        RANDOM.nextBytes(nonce);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(nonce);
    }

    /** The answer to {@code nonce} for the server called {@code server} listening on {@code port}. */
    public static String answer(byte[] secret, String nonce, String server, int port) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] digest = mac.doFinal(("beacon-link|" + nonce + "|" + server + "|" + port).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    /** Constant-time check of an answer. */
    public static boolean verify(byte[] secret, String nonce, String server, int port, String answer) {
        if (answer == null) {
            return false;
        }
        return MessageDigest.isEqual(answer(secret, nonce, server, port).getBytes(StandardCharsets.UTF_8),
                answer.getBytes(StandardCharsets.UTF_8));
    }
}
