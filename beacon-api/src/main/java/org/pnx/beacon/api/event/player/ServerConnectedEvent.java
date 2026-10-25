package org.pnx.beacon.api.event.player;

import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;

import java.util.Optional;

/**
 * Fired once a player completed the login on a server.
 *
 * @param previousServer the server the player came from, if any
 */
public record ServerConnectedEvent(Player player, BackendServer server, Optional<BackendServer> previousServer) {
}
