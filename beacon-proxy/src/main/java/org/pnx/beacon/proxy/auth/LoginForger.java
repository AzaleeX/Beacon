package org.pnx.beacon.proxy.auth;

import org.cloudburstmc.protocol.bedrock.data.auth.PlayerAuthenticationType;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.pnx.beacon.forwarding.ForwardingCodec;
import org.pnx.beacon.forwarding.ForwardingData;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the login Beacon sends to backend servers on behalf of a player.
 * <p>
 * The proxy cannot replay the player's own login: the backend would derive the encryption key from the
 * player's private key, which the proxy does not have, and nothing could carry the player's real IP. So
 * the proxy re-signs the identity with its own key, as a one-link self-signed chain (accepted by
 * PowerNukkitX with {@code xbox-auth} off, or with the Beacon-PNX plugin installed), and adds the signed
 * forwarding data to the client data.
 */
public final class LoginForger {

    private static final long CHAIN_LIFETIME_SECONDS = 24 * 60 * 60;

    private final KeyPair keyPair = Crypto.generateKeyPair();
    private final String publicKey = Crypto.encodePublicKey(keyPair.getPublic());

    /** Key pair the forged identity is bound to; the backend's encryption handshake is derived from it. */
    public KeyPair keyPair() {
        return keyPair;
    }

    public LoginPacket forge(Identity identity, int protocolVersion, InetSocketAddress playerAddress,
                             BeaconConfig.Forwarding forwarding) {
        return forge(identity, protocolVersion, playerAddress, forwarding, null);
    }

    /**
     * @param fromServer the server the player comes from when they switch servers ("" when unknown), null
     *                   when they join the network: the backend may stay quiet about a switch
     */
    public LoginPacket forge(Identity identity, int protocolVersion, InetSocketAddress playerAddress,
                             BeaconConfig.Forwarding forwarding, String fromServer) {
        boolean switching = fromServer != null;
        long now = System.currentTimeMillis();

        Map<String, Object> extraData = new LinkedHashMap<>();
        extraData.put("displayName", identity.name());
        extraData.put("identity", identity.uuid().toString());
        extraData.put("XUID", identity.xuid());
        if (!identity.titleId().isEmpty()) {
            extraData.put("titleId", identity.titleId());
        }
        Map<String, Object> chainClaims = new LinkedHashMap<>();
        chainClaims.put("extraData", extraData);
        chainClaims.put("identityPublicKey", publicKey);
        chainClaims.put("nbf", now / 1000 - 60);
        chainClaims.put("iat", now / 1000);
        chainClaims.put("exp", now / 1000 + CHAIN_LIFETIME_SECONDS);

        Map<String, Object> clientClaims = new LinkedHashMap<>(identity.clientClaims());
        String ip = playerAddress.getAddress() != null
                ? playerAddress.getAddress().getHostAddress()
                : playerAddress.getHostString();
        switch (forwarding.mode()) {
            case BEACON -> {
                ForwardingData data = new ForwardingData(identity.name(), identity.xuid(), identity.uuid(), ip,
                        playerAddress.getPort(), identity.minecraftId(), identity.authenticated(), now, switching,
                        fromServer == null ? "" : fromServer);
                clientClaims.put(ForwardingCodec.CLAIM, ForwardingCodec.encode(data, forwarding.secretBytes()));
                if (forwarding.waterdogClaims()) {
                    putWaterdogClaims(clientClaims, ip, identity);
                }
            }
            case WATERDOG -> putWaterdogClaims(clientClaims, ip, identity);
            case NONE -> {
                // Nothing forwarded: the backend sees the proxy's address.
            }
        }

        LoginPacket login = new LoginPacket();
        login.setClientNetworkVersion(protocolVersion);
        login.setAuthenticationType(PlayerAuthenticationType.SELF_SIGNED);
        login.setChain(List.of(Crypto.sign(keyPair, publicKey, chainClaims)));
        login.setClientJwt(Crypto.sign(keyPair, publicKey, clientClaims));
        return login;
    }

    private static void putWaterdogClaims(Map<String, Object> claims, String ip, Identity identity) {
        claims.put(ForwardingCodec.WATERDOG_IP_CLAIM, ip);
        claims.put(ForwardingCodec.WATERDOG_XUID_CLAIM, identity.xuid());
    }
}
