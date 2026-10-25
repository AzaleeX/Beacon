package org.pnx.beacon.proxy.auth;

import org.cloudburstmc.protocol.bedrock.data.auth.PlayerAuthenticationType;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.jose4j.json.JsonUtil;
import org.jose4j.jws.JsonWebSignature;
import org.junit.jupiter.api.Test;
import org.pnx.beacon.forwarding.ForwardingCodec;
import org.pnx.beacon.forwarding.ForwardingData;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginForgerTest {

    private static final String SECRET = "a-test-secret-of-sufficient-length";

    private static Identity identity() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("ServerAddress", "play.example.com:19132");
        claims.put("DeviceOS", 7L);
        claims.put("ClientRandomId", 123456789012345L);
        claims.put("SkinData", "AAAA==");
        claims.put("PlatformOnlineId", null);
        return new Identity("Steve", "2535400000000001", UUID.randomUUID(), "unused", true, "MID", "1739947436", claims);
    }

    @Test
    void forgedLoginIsAValidSelfSignedLoginCarryingTheForwardingData() throws Exception {
        LoginForger forger = new LoginForger();
        Identity identity = identity();
        BeaconConfig.Forwarding forwarding = new BeaconConfig.Forwarding(BeaconConfig.ForwardingMode.BEACON, SECRET, true);
        LoginPacket login = forger.forge(identity, 2193, new InetSocketAddress("203.0.113.7", 51000), forwarding);

        assertEquals(2193, login.getClientNetworkVersion());
        assertEquals(PlayerAuthenticationType.SELF_SIGNED, login.getAuthenticationType());
        assertEquals(1, login.getChain().size());

        // What PowerNukkitX does with an offline login: read the single chain link, then check the client
        // data is signed by the key that link names.
        JsonWebSignature chain = new JsonWebSignature();
        chain.setCompactSerialization(login.getChain().getFirst());
        Map<String, Object> chainClaims = JsonUtil.parseJson(chain.getUnverifiedPayload());
        @SuppressWarnings("unchecked")
        Map<String, Object> extra = (Map<String, Object>) chainClaims.get("extraData");
        assertEquals("Steve", extra.get("displayName"));
        assertEquals("2535400000000001", extra.get("XUID"));
        assertEquals(identity.uuid().toString(), extra.get("identity"));

        JsonWebSignature client = new JsonWebSignature();
        client.setCompactSerialization(login.getClientJwt());
        client.setKey(Crypto.parsePublicKey((String) chainClaims.get("identityPublicKey")));
        assertTrue(client.verifySignature());
        Map<String, Object> claims = JsonUtil.parseJson(client.getPayload());
        assertEquals(123456789012345L, claims.get("ClientRandomId"), "numbers must keep their type for PNX");
        assertEquals("203.0.113.7", claims.get(ForwardingCodec.WATERDOG_IP_CLAIM));
        assertEquals("2535400000000001", claims.get(ForwardingCodec.WATERDOG_XUID_CLAIM));

        ForwardingData data = ForwardingCodec.decode((String) claims.get(ForwardingCodec.CLAIM),
                SECRET.getBytes(), Duration.ofSeconds(30), System.currentTimeMillis());
        assertEquals("Steve", data.name());
        assertEquals("203.0.113.7", data.address());
        assertEquals(51000, data.port());
        assertEquals("MID", data.minecraftId());
        assertTrue(data.online());
    }

    @Test
    void forgedLoginPassesBeaconsOwnVerification() throws Exception {
        LoginPacket login = new LoginForger().forge(identity(), 2193, new InetSocketAddress("127.0.0.1", 1),
                new BeaconConfig.Forwarding(BeaconConfig.ForwardingMode.NONE, "", false));
        MojangAuthenticator authenticator = new MojangAuthenticator();
        Identity verified = authenticator.authenticate(login, false);
        assertEquals("Steve", verified.name());
        assertFalse(verified.authenticated());
        assertFalse(verified.clientClaims().containsKey(ForwardingCodec.CLAIM));

        AuthException refused = assertThrows(AuthException.class, () -> authenticator.authenticate(login, true));
        assertEquals(AuthException.Kind.NOT_AUTHENTICATED, refused.kind());
    }

    @Test
    void clientDataSignedByAnotherKeyIsRejected() {
        LoginPacket login = new LoginForger().forge(identity(), 2193, new InetSocketAddress("127.0.0.1", 1),
                new BeaconConfig.Forwarding(BeaconConfig.ForwardingMode.NONE, "", false));
        login.setClientJwt(Crypto.sign(Crypto.generateKeyPair(), Map.of("ServerAddress", "x")));
        AuthException refused = assertThrows(AuthException.class,
                () -> new MojangAuthenticator().authenticate(login, false));
        assertEquals(AuthException.Kind.INVALID, refused.kind());
    }

    @Test
    void handshakeRoundTripDerivesTheSameKeyOnBothSides() throws Exception {
        KeyPair server = Crypto.generateKeyPair();
        KeyPair client = Crypto.generateKeyPair();
        byte[] salt = Crypto.randomSalt();
        Crypto.Handshake handshake = Crypto.readHandshakeJwt(Crypto.createHandshakeJwt(server, salt));
        assertArrayEquals(salt, handshake.salt());
        assertArrayEquals(
                Crypto.deriveKey(server.getPrivate(), client.getPublic(), salt).getEncoded(),
                Crypto.deriveKey(client.getPrivate(), handshake.serverKey(), salt).getEncoded());
    }

    @Test
    void rejectsChainsOfUnexpectedLength() {
        LoginPacket login = new LoginPacket();
        login.setChain(List.of("a", "b"));
        login.setClientJwt("x");
        assertThrows(AuthException.class, () -> new MojangAuthenticator().authenticate(login, false));
    }
}
