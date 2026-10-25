package org.pnx.beacon.api.event.player;

import org.pnx.beacon.api.player.Player;

/**
 * Fired after a player's connection to the proxy closed.
 *
 * @param serverSwitch true when the player is only reconnecting through the proxy to switch servers; a
 *                     {@link LoginEvent} with {@code isServerSwitch()} follows shortly. Plugins that track
 *                     who is online (join/leave messages...) should ignore these.
 */
public record DisconnectEvent(Player player, String reason, boolean serverSwitch) {
}
