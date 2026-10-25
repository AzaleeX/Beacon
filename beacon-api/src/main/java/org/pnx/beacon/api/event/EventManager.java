package org.pnx.beacon.api.event;

import org.pnx.beacon.api.plugin.BeaconPlugin;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Dispatches events to handlers.
 * <p>
 * Handlers never run on network threads: a slow handler delays the action the event belongs to (a login,
 * a server switch) but never stalls other players.
 */
public interface EventManager {

    /** Registers every {@link Subscribe} method of {@code listener}. */
    void register(BeaconPlugin plugin, Object listener);

    <E> void subscribe(BeaconPlugin plugin, Class<E> eventType, PostOrder order, Consumer<? super E> handler);

    void unregisterAll(BeaconPlugin plugin);

    /**
     * Calls every handler in {@link PostOrder} and completes with the event once they all ran. A handler
     * that throws is logged and skipped; it never fails the future.
     */
    <E> CompletableFuture<E> fire(E event);
}
