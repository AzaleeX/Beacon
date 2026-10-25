package org.pnx.beacon.forwarding;

import java.util.Objects;
import java.util.UUID;

/**
 * Identity of a player as verified by the proxy, handed to the backend server inside the login.
 *
 * @param name        Xbox display name
 * @param xuid        Xbox user id, empty for offline-mode players
 * @param uuid        identity UUID the proxy used for the player
 * @param address     the player's real IP address, as seen by the proxy
 * @param port        the player's real source port
 * @param minecraftId PlayFab id from the Minecraft auth token, empty when unknown
 * @param online      whether the proxy verified the identity against Xbox Live
 * @param issuedAt    epoch milliseconds at which the proxy signed this data
 */
public record ForwardingData(String name, String xuid, UUID uuid, String address, int port,
                             String minecraftId, boolean online, long issuedAt) {

    public ForwardingData {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(xuid, "xuid");
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(minecraftId, "minecraftId");
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
    }
}
