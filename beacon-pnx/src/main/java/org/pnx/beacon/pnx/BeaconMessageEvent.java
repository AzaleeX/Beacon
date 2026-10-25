package org.pnx.beacon.pnx;

import org.powernukkitx.event.Event;
import org.powernukkitx.event.HandlerList;

/**
 * A message arrived over the Beacon link, from the proxy or from another server. Fired on the main thread.
 */
public final class BeaconMessageEvent extends Event {

    private static final HandlerList handlers = new HandlerList();

    private final String from;
    private final String channel;
    private final String payload;

    public BeaconMessageEvent(String from, String channel, String payload) {
        this.from = from;
        this.channel = channel;
        this.payload = payload;
    }

    public static HandlerList getHandlers() {
        return handlers;
    }

    /** {@code "proxy"}, or the name of the server that sent it. */
    public String getFrom() {
        return from;
    }

    public String getChannel() {
        return channel;
    }

    public String getPayload() {
        return payload;
    }
}
