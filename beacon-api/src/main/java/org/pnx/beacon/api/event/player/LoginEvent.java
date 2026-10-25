package org.pnx.beacon.api.event.player;

import org.pnx.beacon.api.event.Cancellable;
import org.pnx.beacon.api.player.Player;

import java.util.Objects;

/**
 * Fired after the player's identity was verified, before the proxy connects them to any server.
 * Cancel it to refuse the login.
 */
public final class LoginEvent implements Cancellable {

    private final Player player;
    private final boolean serverSwitch;
    private boolean cancelled;
    private String denyReason = "You are not allowed to join this server.";

    public LoginEvent(Player player, boolean serverSwitch) {
        this.player = Objects.requireNonNull(player, "player");
        this.serverSwitch = serverSwitch;
    }

    public Player getPlayer() {
        return player;
    }

    /**
     * True when the player is reconnecting through the proxy to switch servers rather than joining the
     * network. See {@link DisconnectEvent#serverSwitch()}.
     */
    public boolean isServerSwitch() {
        return serverSwitch;
    }

    public String getDenyReason() {
        return denyReason;
    }

    /** Cancels the login with the given reason. */
    public void deny(String reason) {
        this.denyReason = Objects.requireNonNull(reason, "reason");
        this.cancelled = true;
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
