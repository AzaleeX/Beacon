package org.pnx.beacon.proxy.server;

import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Smart routing: turns server and group names into the servers a player should try, in order.
 * <p>
 * A server name stands for itself. A group name stands for its members, ordered by the configured
 * strategy; with {@code skip-full}, members reporting a full server go last, and so do servers whose TPS
 * (reported over the Beacon link) is below {@code health-check.min-tps}. Availability (offline
 * servers last) and permissions are left to the caller.
 */
public final class Router {

    private Router() {
    }

    public static List<BackendServerImpl> expand(BeaconConfig config, ServerRegistry registry, List<String> names) {
        List<BackendServerImpl> result = new ArrayList<>();
        for (String name : names) {
            List<BackendServerImpl> members = config.isGroup(name)
                    ? order(config.routing(), config.healthCheck().minTps(),
                    java.util.stream.Stream.concat(config.group(name).stream(), registry.dynamicMembers(name).stream())
                            .map(registry::get).flatMap(Optional::stream).toList())
                    : registry.get(name).stream().toList();
            for (BackendServerImpl member : members) {
                if (!result.contains(member)) {
                    result.add(member);
                }
            }
        }
        return result;
    }

    /** Orders the members of a group, best first. Ties keep the configured order. */
    static List<BackendServerImpl> order(BeaconConfig.Routing routing, double minTps, List<BackendServerImpl> members) {
        List<BackendServerImpl> sorted = new ArrayList<>(members);
        switch (routing.strategy()) {
            case FIRST -> {
            }
            case RANDOM -> Collections.shuffle(sorted);
            case LEAST_PLAYERS -> sorted.sort(Comparator.comparingInt(Router::players));
            case LOWEST_LATENCY -> sorted.sort(Comparator.comparingLong(Router::latency));
        }
        if (routing.skipFull()) {
            List<BackendServerImpl> full = sorted.stream().filter(Router::isFull).toList();
            sorted.removeAll(full);
            sorted.addAll(full);
        }
        // Lagging servers last: a player is better off on a server that keeps up.
        List<BackendServerImpl> lagging = sorted.stream().filter(server -> isLagging(server, minTps)).toList();
        sorted.removeAll(lagging);
        sorted.addAll(lagging);
        return sorted;
    }

    /** Whether the server reports a TPS below {@code minTps} over the Beacon link. */
    public static boolean isLagging(BackendServerImpl server, double minTps) {
        return minTps > 0 && server.getHealth().map(health -> health.tps() < minTps).orElse(false);
    }

    /** Players on the server: those sent by this proxy, or what the server reports when it is more. */
    public static int players(BackendServerImpl server) {
        return Math.max(server.getPlayers().size(), server.getStatus().onlinePlayers());
    }

    private static long latency(BackendServerImpl server) {
        long latency = server.getStatus().latencyMillis();
        return latency < 0 ? Long.MAX_VALUE : latency;
    }

    public static boolean isFull(BackendServerImpl server) {
        ServerStatus status = server.getStatus();
        return status.maxPlayers() > 0 && players(server) >= status.maxPlayers();
    }
}
