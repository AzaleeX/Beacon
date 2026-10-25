package org.pnx.beacon.api.player;

/**
 * Outcome of {@link Player#connect}.
 *
 * @param status  what happened
 * @param message human readable detail, empty on success
 */
public record ConnectResult(Status status, String message) {

    public enum Status {
        /** The player is being moved to the server. */
        SUCCESS,
        /** The player is already on that server. */
        ALREADY_CONNECTED,
        /** Another move is in progress. */
        IN_PROGRESS,
        /** A plugin cancelled the move. */
        CANCELLED,
        /** The server could not be reached. */
        SERVER_UNREACHABLE,
        /** The player left before the move completed. */
        PLAYER_DISCONNECTED
    }

    public static ConnectResult of(Status status) {
        return new ConnectResult(status, "");
    }

    public boolean isSuccessful() {
        return this.status == Status.SUCCESS;
    }
}
