package org.pnx.beacon.api.event.player;

import org.pnx.beacon.api.event.Cancellable;
import org.pnx.beacon.api.player.Player;

import java.util.Objects;

/**
 * Fired when a player sends a chat message, before it reaches their server and after Beacon's own chat
 * checks (mute, anti-spam, word filter). The message may be changed or the message cancelled.
 */
public final class PlayerChatEvent implements Cancellable {

    private final Player player;
    private final String originalMessage;
    private String message;
    private boolean cancelled;

    public PlayerChatEvent(Player player, String message) {
        this.player = Objects.requireNonNull(player, "player");
        this.originalMessage = Objects.requireNonNull(message, "message");
        this.message = message;
    }

    public Player getPlayer() {
        return player;
    }

    /** The message the player typed, before the word filter and other plugins. */
    public String getOriginalMessage() {
        return originalMessage;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = Objects.requireNonNull(message, "message");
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
