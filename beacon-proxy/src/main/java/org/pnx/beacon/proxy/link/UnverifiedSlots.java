package org.pnx.beacon.proxy.link;

import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;

/** Counts connections still to prove the secret, in all and per address. Thread-safe. */
final class UnverifiedSlots {

    private final int max;
    private final int maxPerAddress;
    private final Map<String, Integer> byAddress = new HashMap<>();
    private int total;

    UnverifiedSlots(int max, int maxPerAddress) {
        this.max = max;
        this.maxPerAddress = maxPerAddress;
    }

    /** Takes a slot for {@code address}; false when it or the whole port is at its cap. */
    synchronized boolean tryAcquire(InetAddress address) {
        String group = group(address);
        int mine = byAddress.getOrDefault(group, 0);
        if (total >= max || mine >= maxPerAddress) {
            return false;
        }
        byAddress.put(group, mine + 1);
        total++;
        return true;
    }

    synchronized void release(InetAddress address) {
        String group = group(address);
        Integer mine = byAddress.get(group);
        if (mine == null) {
            return;
        }
        if (mine <= 1) {
            byAddress.remove(group);
        } else {
            byAddress.put(group, mine - 1);
        }
        total--;
    }

    /**
     * What counts as one source: an IPv4 address, or an IPv6 /64 (a single machine usually gets a whole /64,
     * so counting each IPv6 address apart would let it open connections without end).
     */
    static String group(InetAddress address) {
        if (address == null) {
            return "";
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 16) {
            StringBuilder prefix = new StringBuilder("v6:");
            for (int i = 0; i < 8; i++) {
                prefix.append(String.format("%02x", bytes[i] & 0xff));
            }
            return prefix.toString();
        }
        return address.getHostAddress();
    }

    synchronized int total() {
        return total;
    }
}
