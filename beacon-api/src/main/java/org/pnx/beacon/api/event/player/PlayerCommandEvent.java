package org.pnx.beacon.api.event.player;

import org.pnx.beacon.api.event.Cancellable;
import org.pnx.beacon.api.player.Player;

import java.util.Objects;

/**
 * Fired when a player runs a command, proxy or server, before Beacon runs it or passes it to their
 * server. Cancelling it drops the command.
 *
 * @see #isProxyCommand()
 */
public final class PlayerCommandEvent implements Cancellable {

    private final Player player;
    private final String command;
    private final boolean proxyCommand;
    private boolean cancelled;

    public PlayerCommandEvent(Player player, String command, boolean proxyCommand) {
        this.player = Objects.requireNonNull(player, "player");
        this.command = Objects.requireNonNull(command, "command");
        this.proxyCommand = proxyCommand;
    }

    public Player getPlayer() {
        return player;
    }

    /** The command line without its leading slash. */
    public String getCommand() {
        return command;
    }

    /** Whether Beacon runs it itself; otherwise it goes to the player's server. */
    public boolean isProxyCommand() {
        return proxyCommand;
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
