package org.pnx.beacon.api.event.player;

import org.pnx.beacon.api.event.Cancellable;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;

import java.util.Objects;

/**
 * Fired before the proxy connects a player to a server. The target may be changed or the connection
 * cancelled.
 */
public final class ServerPreConnectEvent implements Cancellable {

    private final Player player;
    private final BackendServer originalTarget;
    private BackendServer target;
    private boolean cancelled;

    public ServerPreConnectEvent(Player player, BackendServer target) {
        this.player = Objects.requireNonNull(player, "player");
        this.originalTarget = Objects.requireNonNull(target, "target");
        this.target = target;
    }

    public Player getPlayer() {
        return player;
    }

    public BackendServer getOriginalTarget() {
        return originalTarget;
    }

    public BackendServer getTarget() {
        return target;
    }

    public void setTarget(BackendServer target) {
        this.target = Objects.requireNonNull(target, "target");
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }
}
