package org.pnx.beacon.api.server;

import org.pnx.beacon.api.player.Player;

import java.util.Collection;
import java.util.Optional;

/**
 * A backend server known to the proxy.
 */
public interface BackendServer {

    ServerInfo getInfo();

    default String getName() {
        return getInfo().name();
    }

    /** Players currently routed to this server through the proxy. */
    Collection<Player> getPlayers();

    /** Last result of the health check. */
    ServerStatus getStatus();

    /**
     * Live health (TPS, memory...) reported by the server's Beacon-PNX plugin, empty when the server is not
     * linked to the proxy.
     */
    default Optional<ServerHealth> getHealth() {
        return Optional.empty();
    }
}
