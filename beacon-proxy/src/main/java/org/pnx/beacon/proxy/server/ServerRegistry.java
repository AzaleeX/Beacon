package org.pnx.beacon.proxy.server;

import org.pnx.beacon.api.server.ServerInfo;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Backend servers known to the proxy, looked up case-insensitively.
 */
public final class ServerRegistry {

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerRegistry.class);

    private final Map<String, BackendServerImpl> servers = new ConcurrentHashMap<>();
    /** Insertion order, for stable listings. */
    private final List<String> order = new ArrayList<>();
    /** Servers started by auto scaling (lower-case name to group): config reloads leave them alone. */
    private final Map<String, String> dynamic = new ConcurrentHashMap<>();
    /** Servers registered by pairing, kept across config reloads. */
    private final java.util.Set<String> paired = ConcurrentHashMap.newKeySet();
    /**
     * Every server in order, rebuilt on each change (rare): the listing is read by every network thread
     * (routing, command lists, health checks) and must neither lock nor copy.
     */
    private volatile List<BackendServerImpl> snapshot = List.of();

    public Optional<BackendServerImpl> get(String name) {
        return Optional.ofNullable(servers.get(name.toLowerCase(Locale.ROOT)));
    }

    /** Every server, in the order they were added; an unmodifiable snapshot. */
    public Collection<BackendServerImpl> all() {
        return snapshot;
    }

    /** Rebuilds {@link #snapshot}; under the registry's lock. */
    private void changed() {
        List<BackendServerImpl> list = new ArrayList<>(order.size());
        for (String key : order) {
            BackendServerImpl server = servers.get(key);
            if (server != null) {
                list.add(server);
            }
        }
        snapshot = List.copyOf(list);
    }

    public synchronized BackendServerImpl register(ServerInfo info) {
        String key = info.name().toLowerCase(Locale.ROOT);
        if (servers.containsKey(key)) {
            throw new IllegalArgumentException("a server named " + info.name() + " already exists");
        }
        BackendServerImpl server = new BackendServerImpl(info);
        servers.put(key, server);
        order.add(key);
        changed();
        return server;
    }

    /** Adds a server started by auto scaling as a member of {@code group}. */
    public synchronized BackendServerImpl registerDynamic(ServerInfo info, String group) {
        BackendServerImpl server = register(info);
        dynamic.put(info.name().toLowerCase(Locale.ROOT), group);
        return server;
    }

    /** Servers auto scaling added to {@code group}, in the order they were started. */
    public List<String> dynamicMembers(String group) {
        if (dynamic.isEmpty()) {
            return List.of(); // without auto scaling: the common case, asked for on every routing
        }
        List<String> members = new ArrayList<>();
        for (BackendServerImpl server : snapshot) {
            if (group.equalsIgnoreCase(dynamic.get(server.getName().toLowerCase(Locale.ROOT)))) {
                members.add(server.getName());
            }
        }
        return members;
    }

    /** Marks a paired server as registered, so config reloads never remove it. */
    public synchronized void markPaired(String name) {
        paired.add(name.toLowerCase(Locale.ROOT));
    }

    /** Whether the server was registered by pairing rather than by config.yml. */
    public boolean isPaired(String name) {
        return paired.contains(name.toLowerCase(Locale.ROOT));
    }

    /** Changes where a registered server is, keeping its players and status. */
    public synchronized void move(BackendServerImpl server, ServerInfo info) {
        server.updateInfo(info);
    }

    public synchronized boolean unregister(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        dynamic.remove(key);
        order.remove(key);
        boolean removed = servers.remove(key) != null;
        changed();
        return removed;
    }

    /**
     * Applies the server list of a (re)loaded config: new servers are added, changed ones updated and
     * removed ones dropped. Players on a removed server stay where they are.
     */
    public synchronized void apply(BeaconConfig config) {
        for (BeaconConfig.ServerEntry entry : config.servers().values()) {
            ServerInfo info = new ServerInfo(entry.name(), entry.address(), entry.restricted(), entry.transport());
            Optional<BackendServerImpl> existing = get(entry.name());
            if (existing.isPresent()) {
                if (!existing.get().getInfo().equals(info)) {
                    existing.get().updateInfo(info);
                    LOGGER.info("Updated server {} ({})", info.name(), info.address());
                }
            } else {
                register(info);
                LOGGER.info("Added server {} ({})", info.name(), info.address());
            }
        }
        for (BackendServerImpl server : all()) {
            if (!dynamic.containsKey(server.getName().toLowerCase(Locale.ROOT))
                    && !paired.contains(server.getName().toLowerCase(Locale.ROOT))
                    && config.servers().keySet().stream().noneMatch(name -> name.equalsIgnoreCase(server.getName()))) {
                unregister(server.getName());
                LOGGER.info("Removed server {}", server.getName());
            }
        }
    }

    /** First server of {@code names} that exists, is not offline and passes {@code filter}. */
    public Optional<BackendServerImpl> firstAvailable(List<String> names, Predicate<BackendServerImpl> filter) {
        return candidates(names, filter).stream().findFirst();
    }

    /** Servers of {@code names}, in order, that exist, are not offline and pass {@code filter}. */
    public List<BackendServerImpl> candidates(List<String> names, Predicate<BackendServerImpl> filter) {
        List<BackendServerImpl> result = new ArrayList<>();
        for (String name : names) {
            get(name).filter(server -> server.getStatus().isAvailable())
                    .filter(filter)
                    .filter(server -> !result.contains(server))
                    .ifPresent(result::add);
        }
        return result;
    }
}
