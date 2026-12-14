package org.pnx.beacon.proxy.link;

import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;

/** Counts connections still to prove the secret, in all and per address. Thread-safe. */
final class UnverifiedSlots {

    private final int max;
    private final int maxPerAddress;
    private final Map<InetAddress, Integer> byAddress = new HashMap<>();
    private int total;

    UnverifiedSlots(int max, int maxPerAddress) {
        this.max = max;
        this.maxPerAddress = maxPerAddress;
    }

    /** Takes a slot for {@code address}; false when it or the whole port is at its cap. */
    synchronized boolean tryAcquire(InetAddress address) {
        int mine = byAddress.getOrDefault(address, 0);
        if (total >= max || mine >= maxPerAddress) {
            return false;
        }
        byAddress.put(address, mine + 1);
        total++;
        return true;
    }

    synchronized void release(InetAddress address) {
        Integer mine = byAddress.get(address);
        if (mine == null) {
            return;
        }
        if (mine <= 1) {
            byAddress.remove(address);
        } else {
            byAddress.put(address, mine - 1);
        }
        total--;
    }

    synchronized int total() {
        return total;
    }
}
