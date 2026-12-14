package org.pnx.beacon.proxy.auth;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.cloudburstmc.protocol.bedrock.data.auth.PlayerAuthenticationType;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.jose4j.json.JsonUtil;
import org.jose4j.jwk.HttpsJwks;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.jwx.HeaderParameterNames;
import org.jose4j.keys.resolvers.HttpsJwksVerificationKeyResolver;
import org.jose4j.lang.JoseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Verifies who a connecting player is.
 * <p>
 * Current clients send a token issued by Minecraft's multiplayer auth service, verified against the
 * service's published keys (discovered once, then cached and refreshed by jose4j). Older clients send the
 * legacy certificate chain signed by Mojang's root key. Either way, the client JWT (skin, device...) must
 * be signed by the identity key the token or chain vouches for.
 * <p>
 * If the auth service cannot be reached the affected logins fail with a clear message and discovery is
 * retried on the next login after a short back-off; the proxy itself keeps running.
 */
public final class MojangAuthenticator {

    private static final Logger LOGGER = LoggerFactory.getLogger(MojangAuthenticator.class);
    private static final String DISCOVERY_URL =
            "https://client.discovery.minecraft-services.net/api/v1.0/discovery/MinecraftPE/builds/1.0.0.0";
    private static final String AUDIENCE = "api://auth-minecraft-services/multiplayer";
    private static final long RETRY_BACKOFF_NANOS = TimeUnit.SECONDS.toNanos(15);
    private static final long CLOCK_SKEW_SECONDS = 60;
    private static final int MAX_NAME_LENGTH = 64;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final Object discoveryLock = new Object();
    private volatile JwtConsumer tokenConsumer;
    private long nextDiscoveryAttempt;

    /** Starts fetching the auth service metadata so the first player does not wait for it. */
    public void warmUp() {
        Thread.ofVirtual().name("beacon-auth-warmup").start(() -> {
            try {
                tokenConsumer();
                LOGGER.info("Xbox Live authentication service is reachable");
            } catch (AuthException e) {
                LOGGER.warn("Xbox Live authentication service is unreachable for now ({}); will retry on the "
                        + "next login", e.getMessage());
            }
        });
    }

    /**
     * Verifies a login. Blocks on network I/O the first time; call it off the network threads.
     *
     * @param requireXboxAuth reject players not signed in to Xbox Live
     */
    public Identity authenticate(LoginPacket login, boolean requireXboxAuth) throws AuthException {
        Verified verified;
        String token = login.getToken();
        if (token != null && !token.isEmpty()) {
            verified = verifyToken(login.getAuthenticationType(), token);
        } else {
            List<String> chain = login.getChain();
            if (chain == null || chain.isEmpty()) {
                throw new AuthException(AuthException.Kind.INVALID, "login carries neither a token nor a chain");
            }
            verified = verifyChain(chain);
        }

        if (requireXboxAuth && !verified.signed()) {
            throw new AuthException(AuthException.Kind.NOT_AUTHENTICATED, "player is not signed in to Xbox Live");
        }
        if (verified.name() == null || verified.name().isBlank() || verified.name().length() > MAX_NAME_LENGTH) {
            throw new AuthException(AuthException.Kind.INVALID, "invalid display name");
        }
        if (verified.signed() && (verified.xuid() == null || verified.xuid().isEmpty())) {
            throw new AuthException(AuthException.Kind.INVALID, "authenticated identity without an XUID");
        }

        Map<String, Object> clientClaims = verifyClientJwt(login.getClientJwt(), verified.identityKey());
        return new Identity(verified.name(), verified.xuid() == null ? "" : verified.xuid(), verified.uuid(),
                verified.identityKeyBase64(), verified.signed(), verified.minecraftId(), verified.titleId(),
                clientClaims);
    }

    private record Verified(boolean signed, String name, String xuid, UUID uuid, String identityKeyBase64,
                            PublicKey identityKey, String minecraftId, String titleId) {
    }

    private Verified verifyToken(PlayerAuthenticationType type, String token) throws AuthException {
        JwtClaims claims;
        boolean signed;
        try {
            if (type == PlayerAuthenticationType.SELF_SIGNED) {
                claims = new JwtConsumerBuilder()
                        .setSkipSignatureVerification()
                        .setSkipDefaultAudienceValidation()
                        .setRequireExpirationTime()
                        .setAllowedClockSkewInSeconds((int) CLOCK_SKEW_SECONDS)
                        .build()
                        .processToClaims(token);
                signed = false;
            } else if (type == PlayerAuthenticationType.FULL || type == PlayerAuthenticationType.GUEST) {
                claims = tokenConsumer().processToClaims(token);
                signed = true;
            } else {
                throw new AuthException(AuthException.Kind.INVALID, "unsupported authentication type " + type);
            }
        } catch (InvalidJwtException e) {
            throw new AuthException(AuthException.Kind.INVALID, "invalid auth token: " + e.getMessage(), e);
        }
        try {
            String key = claims.getStringClaimValue("cpk");
            String xuid = claims.getStringClaimValue("xid");
            String name = claims.getStringClaimValue("xname");
            if (key == null) {
                throw new AuthException(AuthException.Kind.INVALID, "auth token has no client key");
            }
            UUID uuid = xuid != null && !xuid.isEmpty()
                    ? UUID.nameUUIDFromBytes(xuid.getBytes(StandardCharsets.UTF_8))
                    : UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
            return new Verified(signed, name, xuid, uuid, key, parseKey(key),
                    claims.getStringClaimValue("mid"), null);
        } catch (MalformedClaimException e) {
            throw new AuthException(AuthException.Kind.INVALID, "malformed auth token: " + e.getMessage(), e);
        }
    }

    private Verified verifyChain(List<String> chain) throws AuthException {
        try {
            Map<String, Object> payload;
            boolean signed;
            if (chain.size() == 1) {
                JsonWebSignature jws = new JsonWebSignature();
                jws.setCompactSerialization(chain.getFirst());
                payload = JsonUtil.parseJson(jws.getUnverifiedPayload());
                signed = false;
            } else if (chain.size() == 3) {
                payload = verifyMojangChain(chain);
                signed = true;
            } else {
                throw new AuthException(AuthException.Kind.INVALID, "unexpected chain length " + chain.size());
            }

            String key = (String) payload.get("identityPublicKey");
            if (!(payload.get("extraData") instanceof Map<?, ?> extra) || key == null) {
                throw new AuthException(AuthException.Kind.INVALID, "chain has no identity");
            }
            String name = (String) extra.get("displayName");
            String xuid = (String) extra.get("XUID");
            UUID uuid = UUID.fromString((String) extra.get("identity"));
            return new Verified(signed, name, xuid, uuid, key, parseKey(key), null, (String) extra.get("titleId"));
        } catch (JoseException | ClassCastException | IllegalArgumentException | NullPointerException e) {
            throw new AuthException(AuthException.Kind.INVALID, "malformed login chain: " + e.getMessage(), e);
        }
    }

    /** Each link must be signed by the key the previous one names; the second by Mojang's root key. */
    private Map<String, Object> verifyMojangChain(List<String> chain) throws AuthException, JoseException {
        PublicKey currentKey = null;
        Map<String, Object> payload = null;
        long now = System.currentTimeMillis() / 1000;
        for (int i = 0; i < chain.size(); i++) {
            JsonWebSignature jws = new JsonWebSignature();
            jws.setCompactSerialization(chain.get(i));
            jws.setAlgorithmConstraints(Crypto.ES384_ONLY);
            ECPublicKey headerKey = parseKey(jws.getHeader(HeaderParameterNames.X509_URL));
            if (currentKey == null) {
                currentKey = headerKey;
            } else if (!currentKey.equals(headerKey)) {
                throw new AuthException(AuthException.Kind.INVALID, "broken certificate chain");
            }
            jws.setKey(currentKey);
            if (!jws.verifySignature()) {
                throw new AuthException(AuthException.Kind.INVALID, "certificate chain signature mismatch");
            }
            if (i == 1 && !currentKey.equals(Crypto.MOJANG_ROOT_KEY)) {
                throw new AuthException(AuthException.Kind.NOT_AUTHENTICATED, "chain is not signed by Mojang");
            }
            payload = JsonUtil.parseJson(jws.getPayload());
            if (payload.get("exp") instanceof Number exp && exp.longValue() + CLOCK_SKEW_SECONDS < now) {
                throw new AuthException(AuthException.Kind.INVALID, "certificate chain expired");
            }
            if (payload.get("nbf") instanceof Number nbf && nbf.longValue() - CLOCK_SKEW_SECONDS > now) {
                throw new AuthException(AuthException.Kind.INVALID, "certificate chain not valid yet");
            }
            currentKey = parseKey((String) payload.get("identityPublicKey"));
        }
        return payload;
    }

    private Map<String, Object> verifyClientJwt(String clientJwt, PublicKey identityKey) throws AuthException {
        if (clientJwt == null || clientJwt.isEmpty()) {
            throw new AuthException(AuthException.Kind.INVALID, "missing client data");
        }
        try {
            JsonWebSignature jws = new JsonWebSignature();
            jws.setCompactSerialization(clientJwt);
            jws.setAlgorithmConstraints(Crypto.ES384_ONLY);
            jws.setKey(identityKey);
            if (!jws.verifySignature()) {
                throw new AuthException(AuthException.Kind.INVALID, "client data is not signed by the identity key");
            }
            return JsonUtil.parseJson(jws.getPayload());
        } catch (JoseException e) {
            throw new AuthException(AuthException.Kind.INVALID, "malformed client data: " + e.getMessage(), e);
        }
    }

    private static ECPublicKey parseKey(String base64) throws AuthException {
        if (base64 == null) {
            throw new AuthException(AuthException.Kind.INVALID, "missing public key");
        }
        try {
            return Crypto.parsePublicKey(base64);
        } catch (GeneralSecurityException e) {
            throw new AuthException(AuthException.Kind.INVALID, "invalid public key", e);
        }
    }

    /** JWT consumer for auth tokens, discovering the service's issuer and keys on first use. */
    private JwtConsumer tokenConsumer() throws AuthException {
        JwtConsumer consumer = tokenConsumer;
        if (consumer != null) {
            return consumer;
        }
        synchronized (discoveryLock) {
            if (tokenConsumer != null) {
                return tokenConsumer;
            }
            long now = System.nanoTime();
            if (nextDiscoveryAttempt != 0 && now < nextDiscoveryAttempt) {
                throw new AuthException(AuthException.Kind.SERVICE_UNAVAILABLE,
                        "Xbox Live authentication service is unreachable");
            }
            try {
                JsonObject discovery = getJson(DISCOVERY_URL);
                String serviceUri = discovery.getAsJsonObject("result")
                        .getAsJsonObject("serviceEnvironments")
                        .getAsJsonObject("auth")
                        .getAsJsonObject("prod")
                        .get("serviceUri").getAsString();
                JsonObject openId = getJson(serviceUri + "/.well-known/openid-configuration");
                String issuer = openId.get("issuer").getAsString();
                String jwksUri = openId.get("jwks_uri").getAsString();

                tokenConsumer = new JwtConsumerBuilder()
                        .setVerificationKeyResolver(new HttpsJwksVerificationKeyResolver(signingKeys(jwksUri)))
                        .setRequireExpirationTime()
                        .setRequireSubject()
                        .setAllowedClockSkewInSeconds((int) CLOCK_SKEW_SECONDS)
                        .setExpectedAudience(true, AUDIENCE)
                        .setExpectedIssuer(issuer)
                        .build();
                nextDiscoveryAttempt = 0;
                return tokenConsumer;
            } catch (IOException | RuntimeException e) {
                nextDiscoveryAttempt = now + RETRY_BACKOFF_NANOS;
                throw new AuthException(AuthException.Kind.SERVICE_UNAVAILABLE,
                        "cannot reach the Xbox Live authentication service: " + e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AuthException(AuthException.Kind.SERVICE_UNAVAILABLE, "interrupted", e);
            }
        }
    }

    /** Seconds the last signing keys stay in use while Xbox Live cannot be reached to refresh them. */
    static final long KEEP_KEYS_ON_OUTAGE_SECONDS = 24 * 60 * 60;
    /** How long one refresh of the keys may take: every login waits on it. */
    static final int KEYS_TIMEOUT_MILLIS = 5_000;

    /**
     * The service's signing keys, refreshed when their cache expires. An outage of Xbox Live then keeps the
     * keys already known (24 h) instead of refusing every login, and a slow answer costs 5 s once rather than
     * 20 s per attempt, three attempts, while every login waits.
     */
    static HttpsJwks signingKeys(String jwksUri) {
        org.jose4j.http.Get get = new org.jose4j.http.Get();
        get.setConnectTimeout(KEYS_TIMEOUT_MILLIS);
        get.setReadTimeout(KEYS_TIMEOUT_MILLIS);
        get.setRetries(1);
        HttpsJwks keys = new HttpsJwks(jwksUri);
        keys.setSimpleHttpGet(get);
        keys.setRetainCacheOnErrorDuration(KEEP_KEYS_ON_OUTAGE_SECONDS);
        return keys;
    }

    private JsonObject getJson(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException(url + " answered HTTP " + response.statusCode());
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
}
