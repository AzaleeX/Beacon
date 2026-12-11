package org.pnx.beacon.forwarding;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Signs and verifies {@link ForwardingData}.
 * <p>
 * The token is {@code v1.<payload>.<signature>}, where the payload is the base64url form of a
 * url-encoded {@code key=value&...} string and the signature is HMAC-SHA256 over {@code v1.<payload>}
 * keyed with the secret shared by the proxy and its backends. A backend that verifies the token knows
 * the login went through the proxy, so nobody can join it directly with a forged offline identity.
 */
public final class ForwardingCodec {

    /** Client JWT claim carrying the signed token. */
    public static final String CLAIM = "BeaconForwarding";
    /** WaterdogPE-compatible claims, for backend plugins that already read them. */
    public static final String WATERDOG_IP_CLAIM = "Waterdog_IP";
    public static final String WATERDOG_XUID_CLAIM = "Waterdog_XUID";

    private static final String VERSION = "v1";
    private static final String HMAC = "HmacSHA256";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();
    /** Clocks of proxy and backend may drift a little; tokens from slightly in the future are fine. */
    private static final long FUTURE_SKEW_MILLIS = 5_000;

    private ForwardingCodec() {
    }

    public static String encode(ForwardingData data, byte[] secret) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("name", data.name());
        fields.put("xuid", data.xuid());
        fields.put("uuid", data.uuid().toString());
        fields.put("ip", data.address());
        fields.put("port", Integer.toString(data.port()));
        fields.put("mid", data.minecraftId());
        fields.put("online", Boolean.toString(data.online()));
        fields.put("iat", Long.toString(data.issuedAt()));
        if (data.switching()) {
            // Optional: older backends ignore fields they do not know.
            fields.put("sw", "1");
            if (!data.fromServer().isEmpty()) {
                fields.put("from", data.fromServer());
            }
        }

        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, String> field : fields.entrySet()) {
            if (!query.isEmpty()) {
                query.append('&');
            }
            query.append(field.getKey()).append('=').append(URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8));
        }
        String signed = VERSION + "." + B64.encodeToString(query.toString().getBytes(StandardCharsets.UTF_8));
        return signed + "." + B64.encodeToString(hmac(secret, signed));
    }

    /**
     * Verifies the token and returns its data.
     *
     * @param maxAge how old the token may be; bounds how long a captured login could be replayed
     */
    public static ForwardingData decode(String token, byte[] secret, Duration maxAge, long nowMillis)
            throws ForwardingException {
        if (token == null || token.isEmpty()) {
            throw new ForwardingException("no forwarding data");
        }
        int lastDot = token.lastIndexOf('.');
        int firstDot = token.indexOf('.');
        if (firstDot <= 0 || lastDot == firstDot) {
            throw new ForwardingException("malformed forwarding data");
        }
        if (!VERSION.equals(token.substring(0, firstDot))) {
            throw new ForwardingException("unsupported forwarding version " + token.substring(0, firstDot));
        }

        String signed = token.substring(0, lastDot);
        byte[] signature;
        byte[] payload;
        try {
            signature = B64D.decode(token.substring(lastDot + 1));
            payload = B64D.decode(token.substring(firstDot + 1, lastDot));
        } catch (IllegalArgumentException e) {
            throw new ForwardingException("malformed forwarding data");
        }
        if (!MessageDigest.isEqual(hmac(secret, signed), signature)) {
            throw new ForwardingException("invalid forwarding signature (is the secret the same on the proxy and the server?)");
        }

        Map<String, String> fields = new HashMap<>();
        for (String pair : new String(payload, StandardCharsets.UTF_8).split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                throw new ForwardingException("malformed forwarding field");
            }
            fields.put(pair.substring(0, eq), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }

        try {
            ForwardingData data = new ForwardingData(
                    required(fields, "name"),
                    required(fields, "xuid"),
                    UUID.fromString(required(fields, "uuid")),
                    required(fields, "ip"),
                    Integer.parseInt(required(fields, "port")),
                    required(fields, "mid"),
                    Boolean.parseBoolean(required(fields, "online")),
                    Long.parseLong(required(fields, "iat")),
                    "1".equals(fields.get("sw")),
                    fields.getOrDefault("from", ""));
            long age = nowMillis - data.issuedAt();
            if (age > maxAge.toMillis() || age < -FUTURE_SKEW_MILLIS) {
                throw new ForwardingException("forwarding data expired (check that clocks are in sync)");
            }
            return data;
        } catch (IllegalArgumentException e) {
            throw new ForwardingException("malformed forwarding field: " + e.getMessage());
        }
    }

    private static String required(Map<String, String> fields, String key) throws ForwardingException {
        String value = fields.get(key);
        if (value == null) {
            throw new ForwardingException("missing forwarding field " + key);
        }
        return value;
    }

    private static byte[] hmac(byte[] secret, String data) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(secret, HMAC));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is unavailable", e);
        }
    }
}
