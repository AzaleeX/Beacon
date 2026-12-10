package org.pnx.beacon.api.server;

import java.util.Locale;

/** How the proxy reaches a backend server. */
public enum ServerTransport {
    /** RakNet over UDP, what every Bedrock server software speaks. */
    RAKNET,
    /**
     * NetherNet (WebRTC): HTTP signaling on the server's TCP port, then ICE and DTLS. Spoken by Bedrock
     * Dedicated Server 1.26.60 and later.
     */
    NETHERNET;

    /** The name as written in config.yml. */
    public String configName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Parses {@code raknet} or {@code nethernet}, case ignored; null when it is neither. */
    public static ServerTransport parse(String value) {
        if (value == null) {
            return null;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "raknet" -> RAKNET;
            case "nethernet", "webrtc" -> NETHERNET;
            default -> null;
        };
    }
}
