package org.pnx.beacon.api.event.player;

import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;

import java.util.Objects;
import java.util.Optional;

/**
 * Fired to pick the first server of a player that just logged in. The proxy pre-fills it from forced
 * hosts and the {@code try} list; a plugin may pick another server. When the chosen server cannot be
 * reached, the proxy falls back to the remaining servers of the {@code try} list.
 */
public final class ChooseInitialServerEvent {

    private final Player player;
    private BackendServer initialServer;

    public ChooseInitialServerEvent(Player player, BackendServer initialServer) {
        this.player = Objects.requireNonNull(player, "player");
        this.initialServer = initialServer;
    }

    public Player getPlayer() {
        return player;
    }

    public Optional<BackendServer> getInitialServer() {
        return Optional.ofNullable(initialServer);
    }

    public void setInitialServer(BackendServer server) {
        this.initialServer = server;
    }
}
