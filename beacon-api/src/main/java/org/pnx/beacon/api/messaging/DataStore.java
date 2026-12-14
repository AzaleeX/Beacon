package org.pnx.beacon.api.messaging;

import java.util.Map;
import java.util.Optional;

/**
 * Key-value data shared by the whole network: the proxy and every linked server read and write the same
 * values, and servers are told about every change at once. Values are text, usually JSON. The store is
 * saved on disk by the proxy, so it survives restarts.
 * <p>
 * Good for small shared state: network-wide settings, event flags, counters, player preferences. Not a
 * database: keep values small.
 */
public interface DataStore {

    Optional<String> get(String key);

    /**
     * Sets {@code key}; a null value removes it.
     *
     * @throws IllegalArgumentException when the key is empty or longer than 256 characters, the value is
     *                                  longer than 65536 characters, or the store already holds 10000 keys
     *                                  and {@code key} is a new one
     */
    void set(String key, String value);

    void remove(String key);

    /** Every entry whose key starts with {@code prefix} (empty for all). */
    Map<String, String> entries(String prefix);
}
