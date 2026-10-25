package org.pnx.beacon.api.event.player;

import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;

import java.util.Objects;
import java.util.Optional;

/**
 * Fired when a server kicks a player or its connection is lost. By default the proxy moves the player to
 * the next available fallback server (when fallback is enabled) and otherwise disconnects them.
 */
public final class KickedFromServerEvent {

    public enum Action {
        /** Move the player to {@link #getRedirectServer()}. */
        REDIRECT,
        /** Disconnect the player from the proxy. */
        DISCONNECT
    }

    private final Player player;
    private final BackendServer server;
    private final String reason;
    private Action action;
    private BackendServer redirectServer;
    private String message;

    /**
     * @param fallback server the proxy would move the player to, or null when none is available
     * @param message  default message: a chat notice when redirecting, the disconnect screen otherwise
     */
    public KickedFromServerEvent(Player player, BackendServer server, String reason, BackendServer fallback,
                                 String message) {
        this.player = Objects.requireNonNull(player, "player");
        this.server = Objects.requireNonNull(server, "server");
        this.reason = Objects.requireNonNull(reason, "reason");
        this.redirectServer = fallback;
        this.action = fallback != null ? Action.REDIRECT : Action.DISCONNECT;
        this.message = Objects.requireNonNull(message, "message");
    }

    public Player getPlayer() {
        return player;
    }

    public BackendServer getServer() {
        return server;
    }

    /** Kick message sent by the server, or a description of the connection failure. */
    public String getReason() {
        return reason;
    }

    public Action getAction() {
        return action;
    }

    public Optional<BackendServer> getRedirectServer() {
        return Optional.ofNullable(redirectServer);
    }

    /** Message shown to the player: the disconnect screen, or a chat notice after a redirect. */
    public String getMessage() {
        return message;
    }

    public void redirect(BackendServer server, String message) {
        this.action = Action.REDIRECT;
        this.redirectServer = Objects.requireNonNull(server, "server");
        this.message = Objects.requireNonNull(message, "message");
    }

    public void disconnect(String message) {
        this.action = Action.DISCONNECT;
        this.message = Objects.requireNonNull(message, "message");
    }
}
