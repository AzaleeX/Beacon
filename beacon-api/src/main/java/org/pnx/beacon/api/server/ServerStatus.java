package org.pnx.beacon.api.server;

/**
 * Health of a backend server, refreshed by the proxy's periodic ping.
 *
 * @param state           reachability
 * @param latencyMillis   round-trip time of the last ping, -1 when unreachable
 * @param onlinePlayers   player count the server advertises, -1 when unknown
 * @param maxPlayers      player limit the server advertises, -1 when unknown
 * @param motd            MOTD the server advertises
 * @param lastCheckMillis epoch milliseconds of the last check, 0 if never checked
 */
public record ServerStatus(State state, long latencyMillis, int onlinePlayers, int maxPlayers, String motd,
                           long lastCheckMillis) {

    public enum State {
        /** Not checked yet. */
        UNKNOWN,
        ONLINE,
        OFFLINE
    }

    public static final ServerStatus UNKNOWN = new ServerStatus(State.UNKNOWN, -1, -1, -1, "", 0);

    /** Unknown counts as available so a server is never skipped before its first check. */
    public boolean isAvailable() {
        return this.state != State.OFFLINE;
    }
}
