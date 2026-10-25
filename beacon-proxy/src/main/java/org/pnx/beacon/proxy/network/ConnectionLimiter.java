package org.pnx.beacon.proxy.network;

import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * Caps simultaneous connections and login attempts per IP address, so a single host cannot exhaust the
 * proxy or hammer Xbox Live verification.
 */
public final class ConnectionLimiter {

    private static final long LOGIN_WINDOW_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final int maxConnectionsPerIp;
    private final int loginsPerMinute;
    private final ConcurrentMap<InetAddress, Integer> connections = new ConcurrentHashMap<>();
    private final ConcurrentMap<InetAddress, Deque<Long>> logins = new ConcurrentHashMap<>();

    /** A limit of 0 disables it. */
    public ConnectionLimiter(int maxConnectionsPerIp, int loginsPerMinute) {
        this.maxConnectionsPerIp = maxConnectionsPerIp;
        this.loginsPerMinute = loginsPerMinute;
    }

    /** Counts a new connection; returns false, counting nothing, when the address is at its limit. */
    public boolean tryOpen(InetAddress address) {
        if (maxConnectionsPerIp <= 0) {
            return true;
        }
        boolean[] accepted = {false};
        connections.compute(address, (key, count) -> {
            int current = count == null ? 0 : count;
            if (current >= maxConnectionsPerIp) {
                return count;
            }
            accepted[0] = true;
            return current + 1;
        });
        return accepted[0];
    }

    public void close(InetAddress address) {
        if (maxConnectionsPerIp <= 0) {
            return;
        }
        connections.computeIfPresent(address, (key, count) -> count <= 1 ? null : count - 1);
    }

    /** Records a login attempt; returns false when the address made too many in the last minute. */
    public boolean tryLogin(InetAddress address) {
        return tryLogin(address, System.nanoTime());
    }

    boolean tryLogin(InetAddress address, long nowNanos) {
        if (loginsPerMinute <= 0) {
            return true;
        }
        boolean[] accepted = {false};
        logins.compute(address, (key, attempts) -> {
            Deque<Long> window = attempts == null ? new ArrayDeque<>() : attempts;
            while (!window.isEmpty() && nowNanos - window.peekFirst() > LOGIN_WINDOW_NANOS) {
                window.pollFirst();
            }
            if (window.size() < loginsPerMinute) {
                window.addLast(nowNanos);
                accepted[0] = true;
            }
            return window;
        });
        return accepted[0];
    }

    /** Forgets login windows that expired; called periodically. */
    public void cleanup() {
        long now = System.nanoTime();
        for (InetAddress address : logins.keySet()) {
            logins.computeIfPresent(address, (key, window) -> {
                while (!window.isEmpty() && now - window.peekFirst() > LOGIN_WINDOW_NANOS) {
                    window.pollFirst();
                }
                return window.isEmpty() ? null : window;
            });
        }
    }
}
