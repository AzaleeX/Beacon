package org.pnx.beacon.proxy.scaling;

import org.pnx.beacon.api.server.ServerInfo;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Auto scaling: keeps each scaled group between its minimum and maximum number of started servers,
 * starting one when the group gets busy and stopping servers that stayed empty.
 * <p>
 * A new server joins the group (and gets players) only once it answers pings; until then it is
 * "starting". Servers started here are registered at runtime, so config reloads do not drop them.
 */
public final class ScalingManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final long STOP_GRACE_MILLIS = 30_000;

    /** A server started by auto scaling. */
    public record Managed(String name, String group, int port, ServerLauncher.Instance instance, long startedMillis,
                          boolean ready, long emptySinceMillis) {

        Managed withReady() {
            return new Managed(name, group, port, instance, startedMillis, true, System.currentTimeMillis());
        }

        Managed withEmptySince(long millis) {
            return new Managed(name, group, port, instance, startedMillis, ready, millis);
        }
    }

    private final BeaconProxy proxy;
    private final ServerLauncher launcher;
    private final Map<String, Managed> managed = new ConcurrentHashMap<>();

    public ScalingManager(BeaconProxy proxy, ServerLauncher launcher) {
        this.proxy = proxy;
        this.launcher = launcher;
    }

    /** Servers started by auto scaling, by name. */
    public List<Managed> managed() {
        return List.copyOf(managed.values());
    }

    /** One scaling round for every group; runs every few seconds. */
    public synchronized void tick() {
        BeaconConfig.Scaling settings = proxy.config().scaling();
        if (!settings.enabled()) {
            return;
        }
        long now = System.currentTimeMillis();
        // Servers still starting are pinged all at once: one by one, a few slow starts held the scaling
        // lock (and the operator's scale commands) for seconds.
        Map<Managed, java.util.concurrent.CompletableFuture<ServerStatus>> pings = new java.util.LinkedHashMap<>();
        for (Managed server : List.copyOf(managed.values())) {
            if (!server.instance().isAlive()) {
                LOGGER.warn("Auto-scaled server {} exited", server.name());
                forget(server);
            } else if (!server.ready()) {
                BeaconConfig.ScalingGroup rules = settings.groups().get(server.group());
                if (rules != null) {
                    pings.put(server, proxy.pinger().ping(new InetSocketAddress(rules.host(), server.port()),
                            Duration.ofMillis(1500)));
                }
            }
        }
        pings.forEach((server, ping) -> checkStarted(server, settings.groups().get(server.group()), ping.join(), now));
        settings.groups().forEach((group, rules) -> scale(group, rules, now));
    }

    private void scale(String group, BeaconConfig.ScalingGroup rules, long now) {
        List<Managed> mine = managed.values().stream().filter(server -> server.group().equals(group)).toList();
        boolean starting = mine.stream().anyMatch(server -> !server.ready());
        if (mine.size() < rules.min()) {
            if (!starting) {
                start(group, rules, "keeping " + rules.min() + " server(s) up");
            }
            return;
        }
        List<BackendServerImpl> servers = members(group);
        int players = servers.stream().mapToInt(server -> server.getPlayers().size()).sum();
        int capacity = servers.stream().mapToInt(server -> capacity(server, rules)).sum();
        double load = capacity == 0 ? 1 : (double) players / capacity;
        if (load >= rules.scaleUpAt() && mine.size() < rules.max() && !starting) {
            start(group, rules, String.format(Locale.ROOT, "%d/%d players (%.0f%%)", players, capacity, load * 100));
            return;
        }
        // Scale down: one empty server at a time, never below the minimum.
        for (Managed server : mine) {
            if (!server.ready()) {
                continue;
            }
            Optional<BackendServerImpl> backend = proxy.servers().get(server.name());
            boolean empty = backend.map(found -> found.getPlayers().isEmpty()).orElse(true);
            if (!empty) {
                managed.put(server.name(), server.withEmptySince(0));
            } else if (server.emptySinceMillis() == 0) {
                managed.put(server.name(), server.withEmptySince(now));
            } else if (now - server.emptySinceMillis() >= rules.idleSeconds() * 1000L
                    && managed.values().stream().filter(other -> other.group().equals(group)).count() > rules.min()) {
                stop(server, "empty for " + rules.idleSeconds() + " s");
                return;
            }
        }
    }

    private List<BackendServerImpl> members(String group) {
        List<BackendServerImpl> members = new ArrayList<>();
        for (String name : proxy.config().group(group)) {
            proxy.servers().get(name).ifPresent(members::add);
        }
        for (String name : proxy.servers().dynamicMembers(group)) {
            proxy.servers().get(name).ifPresent(members::add);
        }
        return members;
    }

    private static int capacity(BackendServerImpl server, BeaconConfig.ScalingGroup rules) {
        int reported = server.getHealth().map(health -> health.maxPlayers())
                .orElse(server.getStatus().maxPlayers());
        return reported > 0 ? reported : rules.playersPerServer();
    }

    /** Starts one more server for {@code group}; returns its name, or empty when it could not. */
    public synchronized Optional<String> start(String group, BeaconConfig.ScalingGroup rules, String reason) {
        int port = freePort(rules);
        if (port < 0) {
            LOGGER.error("Cannot scale {} up: no free port in {}", group, rules.ports());
            return Optional.empty();
        }
        String name = nextName(group);
        try {
            ServerLauncher.Instance instance = launcher.start(rules, name, port);
            managed.put(name, new Managed(name, group, port, instance, System.currentTimeMillis(), false, 0));
            LOGGER.info("Scaling {} up: starting {} ({})", group, name, reason);
            proxy.publish("scaling", Map.of("group", group, "server", name, "action", "starting"));
            return Optional.of(name);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Cannot start {} for {}: {}", name, group, e.getMessage());
            return Optional.empty();
        }
    }

    /** Stops the newest ready server of {@code group}; returns its name. */
    public synchronized Optional<String> stopOne(String group) {
        Optional<Managed> newest = managed.values().stream()
                .filter(server -> server.group().equals(group))
                .max(java.util.Comparator.comparingLong(Managed::startedMillis));
        newest.ifPresent(server -> stop(server, "asked by an operator"));
        return newest.map(Managed::name);
    }

    private void checkStarted(Managed server, BeaconConfig.ScalingGroup rules, ServerStatus status, long now) {
        InetSocketAddress address = new InetSocketAddress(rules.host(), server.port());
        if (status.state() == ServerStatus.State.ONLINE) {
            BackendServerImpl backend = proxy.servers().get(server.name())
                    .orElseGet(() -> proxy.servers().registerDynamic(new ServerInfo(server.name(), address, false), server.group()));
            backend.setStatus(status);
            managed.put(server.name(), server.withReady());
            LOGGER.info("{} is up and joins {}", server.name(), server.group());
            proxy.publish("scaling", Map.of("group", server.group(), "server", server.name(), "action", "ready"));
        } else if (now - server.startedMillis() > rules.startTimeoutSeconds() * 1000L) {
            stop(server, "did not answer within " + rules.startTimeoutSeconds() + " s");
        }
    }

    private void stop(Managed server, String reason) {
        LOGGER.info("Scaling {} down: stopping {} ({})", server.group(), server.name(), reason);
        // Out of routing first, so nobody is sent there while it shuts down.
        forget(server);
        server.instance().stop(STOP_GRACE_MILLIS);
        proxy.publish("scaling", Map.of("group", server.group(), "server", server.name(), "action", "stopping"));
    }

    private void forget(Managed server) {
        managed.remove(server.name());
        proxy.servers().get(server.name()).ifPresent(backend -> {
            if (!backend.getPlayers().isEmpty()) {
                proxy.evacuate(backend, server.name() + " is shutting down");
            }
        });
        proxy.servers().unregister(server.name());
    }

    /** Stops every started server, when the proxy stops and the group asks for it. */
    public synchronized void shutdown() {
        if (managed.isEmpty()) {
            return; // nothing started, and the config may not even have loaded (a startup that failed)
        }
        BeaconConfig config = proxy.config();
        for (Managed server : List.copyOf(managed.values())) {
            BeaconConfig.ScalingGroup rules = config == null ? null : config.scaling().groups().get(server.group());
            if (rules == null || rules.stopOnShutdown()) {
                stop(server, "the proxy is stopping");
            }
        }
    }

    private String nextName(String group) {
        for (int i = 1; ; i++) {
            String name = group + "-" + i;
            if (!managed.containsKey(name) && proxy.servers().get(name).isEmpty()) {
                return name;
            }
        }
    }

    private int freePort(BeaconConfig.ScalingGroup rules) {
        // Every port in use, gathered once rather than for each port of the range.
        java.util.Set<Integer> used = new java.util.HashSet<>();
        managed.values().forEach(server -> used.add(server.port()));
        proxy.servers().all().forEach(server -> used.add(server.getInfo().address().getPort()));
        for (int port = rules.firstPort(); port <= rules.lastPort(); port++) {
            if (!used.contains(port) && isFree(rules.host(), port)) {
                return port;
            }
        }
        return -1;
    }

    private static boolean isFree(String host, int port) {
        try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress(host, port))) {
            return true;
        } catch (SocketException e) {
            return false;
        }
    }
}
