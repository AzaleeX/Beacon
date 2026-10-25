package org.pnx.beacon.api.server;

/**
 * Live health of a server, reported every few seconds by its Beacon-PNX plugin over the Beacon link.
 *
 * @param tps           average ticks per second (20 is perfect)
 * @param tickUsage     average share of the tick budget used, in percent
 * @param memoryUsed    heap in use, in bytes
 * @param memoryMax     heap limit, in bytes
 * @param players       players on the server
 * @param maxPlayers    player limit of the server
 * @param updatedMillis epoch milliseconds of the report
 */
public record ServerHealth(double tps, double tickUsage, long memoryUsed, long memoryMax, int players, int maxPlayers,
                           long updatedMillis) {

    /** Heap in use, in percent of the limit. */
    public double memoryPercent() {
        return memoryMax <= 0 ? 0 : memoryUsed * 100.0 / memoryMax;
    }
}
