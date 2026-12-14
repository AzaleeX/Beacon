package org.pnx.beacon.proxy.maintenance;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.scheduler.ScheduledTask;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.pnx.beacon.proxy.session.ProxiedPlayer;
import org.pnx.beacon.proxy.util.Durations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Maintenance of the whole network or of single servers, persisted in {@code maintenance.json}.
 * <p>
 * Network maintenance refuses new players and disconnects the ones online; server maintenance takes the
 * server out of routing and moves its players to another server. Players with
 * {@value #BYPASS} are never affected. Either can start after a countdown announced to the players
 * concerned.
 */
public final class MaintenanceManager {

    public static final String BYPASS = "beacon.maintenance.bypass";
    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final String NETWORK = "";
    /** Seconds before the start at which a countdown is announced. */
    private static final long[] ANNOUNCEMENTS = {3600, 1800, 900, 600, 300, 120, 60, 30, 10, 5, 4, 3, 2, 1};

    private record State(boolean network, List<String> servers) {
    }

    private final BeaconProxy proxy;
    private final Path file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Set<String> servers = ConcurrentHashMap.newKeySet();
    private final Map<String, List<ScheduledTask>> countdowns = new ConcurrentHashMap<>();
    private volatile boolean network;
    /** Told about every change made here (not those applied from another proxy): target, enabled. */
    private volatile BiConsumer<String, Boolean> changes = (target, enabled) -> {
    };

    public MaintenanceManager(BeaconProxy proxy, Path file) {
        this.proxy = proxy;
        this.file = file;
    }

    public void load() {
        if (Files.notExists(file)) {
            return;
        }
        try {
            State state = gson.fromJson(Files.readString(file, StandardCharsets.UTF_8), State.class);
            if (state != null) {
                network = state.network();
                if (state.servers() != null) {
                    state.servers().forEach(server -> servers.add(server.toLowerCase(Locale.ROOT)));
                }
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Cannot read {}: {}", file, e.getMessage());
        }
        if (network) {
            LOGGER.warn("The network is in maintenance: only players with {} can join", BYPASS);
        }
        if (!servers.isEmpty()) {
            LOGGER.warn("Servers in maintenance: {}", String.join(", ", servers()));
        }
    }

    /** Saves off the caller's thread: maintenance is often set by a command, on a player's network thread. */
    private final org.pnx.beacon.proxy.util.BackgroundSaver saver =
            new org.pnx.beacon.proxy.util.BackgroundSaver("beacon-maintenance-save", this::save);

    private synchronized void save() {
        try {
            org.pnx.beacon.proxy.util.AtomicFiles.writeString(file, gson.toJson(new State(network, servers())));
        } catch (IOException e) {
            LOGGER.error("Cannot save {}: {}", file, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ state

    public boolean isNetwork() {
        return network;
    }

    public boolean isServer(String server) {
        return servers.contains(server.toLowerCase(Locale.ROOT));
    }

    public List<String> servers() {
        return List.copyOf(new TreeSet<>(servers));
    }

    /** Whether {@code player} may join {@code server} as far as maintenance is concerned. */
    public boolean isOpen(String server, Player player) {
        return !isServer(server) || player.hasPermission(BYPASS);
    }

    /** Pending countdowns: "network" or server names. */
    public List<String> pending() {
        return countdowns.keySet().stream().map(key -> key.equals(NETWORK) ? "network" : key).sorted().toList();
    }

    // ------------------------------------------------------------------ changes

    public void onChange(BiConsumer<String, Boolean> changes) {
        this.changes = changes;
    }

    /** Turns network maintenance on (after {@code delay}, when positive) or off (at once). */
    public void setNetwork(boolean enabled, Duration delay) {
        cancel(NETWORK);
        if (!enabled) {
            endNetwork(true);
            return;
        }
        countdown(NETWORK, delay, proxy::getPlayers, () -> startNetwork(true));
    }

    /** Turns maintenance of {@code server} on (after {@code delay}, when positive) or off (at once). */
    public void setServer(BackendServerImpl server, boolean enabled, Duration delay) {
        String key = server.getName().toLowerCase(Locale.ROOT);
        cancel(key);
        if (!enabled) {
            endServer(server.getName(), true);
            return;
        }
        countdown(key, delay, server::getPlayers, () -> startServer(server, true));
    }

    /** A change made on another proxy of the cluster: applied at once, never sent back. */
    public void applyRemote(String target, boolean enabled) {
        if (target.equalsIgnoreCase("network")) {
            cancel(NETWORK);
            if (enabled && !network) {
                startNetwork(false);
            } else if (!enabled) {
                endNetwork(false);
            }
            return;
        }
        cancel(target);
        Optional<BackendServerImpl> server = proxy.servers().get(target);
        if (enabled && server.isPresent() && !isServer(target)) {
            startServer(server.get(), false);
        } else if (!enabled) {
            endServer(target, false);
        }
    }

    private void endNetwork(boolean local) {
        if (network) {
            network = false;
            saver.request();
            LOGGER.info("Network maintenance is over");
            proxy.publish("maintenance", Map.of("target", "network", "enabled", false));
            if (local) {
                changes.accept("network", false);
            }
        }
    }

    private void endServer(String name, boolean local) {
        if (servers.remove(name.toLowerCase(Locale.ROOT))) {
            saver.request();
            LOGGER.info("Maintenance of {} is over", name);
            proxy.publish("maintenance", Map.of("target", name, "enabled", false));
            if (local) {
                changes.accept(name, false);
            }
        }
    }

    /** Cancels a pending countdown: {@code "network"} or a server name. */
    public boolean cancel(String target) {
        String key = target.equalsIgnoreCase("network") ? NETWORK : target.toLowerCase(Locale.ROOT);
        List<ScheduledTask> tasks = countdowns.remove(key);
        if (tasks == null) {
            return false;
        }
        tasks.forEach(ScheduledTask::cancel);
        return true;
    }

    private void countdown(String key, Duration delay, Supplier<Collection<Player>> audience,
                           Runnable start) {
        if (delay == null || delay.isZero() || delay.isNegative()) {
            start.run();
            return;
        }
        List<ScheduledTask> tasks = new ArrayList<>();
        long total = delay.toSeconds();
        announce(audience, Duration.ofSeconds(total));
        for (long mark : ANNOUNCEMENTS) {
            if (mark < total) {
                tasks.add(proxy.getScheduler().runLater(null, () -> announce(audience, Duration.ofSeconds(mark)),
                        Duration.ofSeconds(total - mark)));
            }
        }
        tasks.add(proxy.getScheduler().runLater(null, () -> {
            countdowns.remove(key);
            start.run();
        }, delay));
        countdowns.put(key, tasks);
        LOGGER.info("Maintenance of {} starts in {}", key.equals(NETWORK) ? "the network" : key, Durations.format(delay));
    }

    private void announce(Supplier<Collection<Player>> audience, Duration left) {
        String message = proxy.config().messages().get("maintenance-countdown", "time", Durations.format(left));
        audience.get().forEach(player -> player.sendMessage(message));
    }

    private void startNetwork(boolean local) {
        network = true;
        saver.request();
        if (local) {
            changes.accept("network", true);
        }
        BeaconConfig.Messages messages = proxy.config().messages();
        int kicked = 0;
        for (Player player : proxy.getPlayers()) {
            if (!player.hasPermission(BYPASS)) {
                player.disconnect(messages.get("maintenance"));
                kicked++;
            }
        }
        LOGGER.warn("The network is now in maintenance ({} player(s) disconnected)", kicked);
        proxy.publish("maintenance", Map.of("target", "network", "enabled", true));
    }

    private void startServer(BackendServerImpl server, boolean local) {
        servers.add(server.getName().toLowerCase(Locale.ROOT));
        saver.request();
        if (local) {
            changes.accept(server.getName(), true);
        }
        BeaconConfig config = proxy.config();
        int moved = 0;
        for (Player player : List.copyOf(server.getPlayers())) {
            if (player.hasPermission(BYPASS) || !(player instanceof ProxiedPlayer proxied)) {
                continue;
            }
            Optional<BackendServerImpl> target = proxied.route(config.fallbackServers()).stream()
                    .filter(candidate -> candidate != server && candidate.getStatus().isAvailable())
                    .findFirst();
            if (target.isPresent()) {
                proxied.connect(target.get(), config.messages().get("maintenance-moved",
                        "server", server.getName(), "target", target.get().getName()));
                moved++;
            } else {
                proxied.disconnect(config.messages().get("maintenance-server", "server", server.getName()));
            }
        }
        LOGGER.warn("{} is now in maintenance ({} player(s) moved)", server.getName(), moved);
        proxy.publish("maintenance", Map.of("target", server.getName(), "enabled", true));
    }

    /** Stops pending countdowns, when the proxy stops. */
    public void shutdown() {
        List.copyOf(countdowns.keySet()).forEach(key -> cancel(key.equals(NETWORK) ? "network" : key));
        saver.close();
    }
}
