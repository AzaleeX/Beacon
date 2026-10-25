package org.pnx.beacon.pnx;

import org.powernukkitx.event.Event;
import org.powernukkitx.event.HandlerList;

/** A value of the network's shared data changed. Fired on the main thread. */
public final class BeaconDataEvent extends Event {

    private static final HandlerList handlers = new HandlerList();

    private final String key;
    private final String value;

    public BeaconDataEvent(String key, String value) {
        this.key = key;
        this.value = value;
    }

    public static HandlerList getHandlers() {
        return handlers;
    }

    public String getKey() {
        return key;
    }

    /** The new value, null when it was removed. */
    public String getValue() {
        return value;
    }
}
