package org.pnx.beacon.api.messaging;

import org.pnx.beacon.api.server.BackendServer;

/**
 * Messages between the proxy and the servers, over the Beacon link to each server's Beacon-PNX plugin.
 * <p>
 * A message has a channel (pick a name of your own, such as {@code "myplugin:sync"}) and a payload, any
 * text; JSON is the usual choice. Server plugins receive it as a {@code BeaconMessageEvent} and can answer
 * the same way; the proxy fires {@link org.pnx.beacon.api.event.server.ServerMessageEvent} for theirs.
 */
public interface Messenger {

    /** Whether {@code server} is connected to the proxy over the link. */
    boolean isLinked(BackendServer server);

    /** Sends a message to one server; false when it is not linked. */
    boolean send(BackendServer server, String channel, String payload);

    /** Sends a message to every linked server; returns how many got it. */
    int broadcast(String channel, String payload);

    /** Runs a command in the console of {@code server}; false when it is not linked. */
    boolean dispatchCommand(BackendServer server, String command);
}
