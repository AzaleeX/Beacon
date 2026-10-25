package org.pnx.beacon.proxy.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;

/**
 * Bot attack detection. When new connections arrive faster than a threshold, the network enters attack
 * mode for a while: only players who already played here may join, so a wave of fresh bot accounts
 * cannot fill the servers.
 */
public final class AntiBot {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    private final LongSupplier clock;
    private final Deque<Long> recent = new ArrayDeque<>();
    private volatile long attackUntil;
    private volatile boolean forced;

    public AntiBot() {
        this(System::currentTimeMillis);
    }

    AntiBot(LongSupplier clock) {
        this.clock = clock;
    }

    /** Counts a new connection; turns attack mode on when the last second saw more than {@code perSecond}. */
    public synchronized void onConnection(int perSecond, int attackMinutes) {
        if (perSecond <= 0) {
            return;
        }
        long now = clock.getAsLong();
        recent.addLast(now);
        while (!recent.isEmpty() && recent.peekFirst() <= now - 1000) {
            recent.pollFirst();
        }
        if (recent.size() > perSecond) {
            boolean starting = !isUnderAttack();
            attackUntil = now + attackMinutes * 60_000L;
            if (starting) {
                LOGGER.warn("Bot attack detected ({} connections in a second): only known players can join for {} min",
                        recent.size(), attackMinutes);
            }
        }
    }

    public boolean isUnderAttack() {
        return forced || clock.getAsLong() < attackUntil;
    }

    /** Turns attack mode on or off by hand (/firewall attack). */
    public void setForced(boolean forced) {
        this.forced = forced;
        if (!forced) {
            attackUntil = 0;
        }
    }
}
