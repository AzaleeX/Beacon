package org.pnx.beacon.api.event;

/**
 * Order in which handlers see an event; {@link #LAST} has the final say.
 */
public enum PostOrder {
    FIRST,
    EARLY,
    NORMAL,
    LATE,
    LAST
}
