package org.pnx.beacon.api.event.server;

import org.pnx.beacon.api.server.BackendServer;

/**
 * A server's Beacon-PNX plugin sent a message to the proxy.
 *
 * @param server  the sender
 * @param channel the channel the plugin chose
 * @param payload the text sent, usually JSON
 */
public record ServerMessageEvent(BackendServer server, String channel, String payload) {
}
