package org.pnx.beacon.proxy.queue;

import org.pnx.beacon.api.event.PostOrder;
import org.pnx.beacon.api.event.player.DisconnectEvent;
import org.pnx.beacon.api.event.player.ServerConnectedEvent;
import org.pnx.beacon.api.player.ConnectResult;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.pnx.beacon.proxy.server.Router;
import org.pnx.beacon.proxy.session.ProxiedPlayer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Connection priorities: a waiting line for each full server, served highest priority first, then in
 * order of arrival. Queued players stay where they are and see their position; they are sent over as
 * soon as the server has room. Also decides who may use the reserved slots of a full network.
 */
public final class QueueManager {

    /** Players with this permission skip queues. */
    public static final String BYPASS = "beacon.queue.bypass";
    /** How long a player sent from a queue counts as arriving, while their transfer runs. */
    private static final long ARRIVAL_MILLIS = 15_000;

    record Entry(UUID player, String server, int priority, long sequence) {
    }

    private final BeaconProxy proxy;
    private final AtomicLong sequence = new AtomicLong();
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    /** Players sent from a queue and not arrived yet, by server: their slot is taken already. */
    private final Map<UUID, Arrival> arriving = new ConcurrentHashMap<>();

    private record Arrival(String server, long until) {
    }

    public QueueManager(BeaconProxy proxy) {
        this.proxy = proxy;
        proxy.getEventManager().subscribe(null, DisconnectEvent.class, PostOrder.LAST, event -> {
            if (!event.serverSwitch()) {
                entries.remove(event.player().getUniqueId());
                arriving.remove(event.player().getUniqueId());
            }
        });
        proxy.getEventManager().subscribe(null, ServerConnectedEvent.class, PostOrder.LAST, event -> {
            arriving.remove(event.player().getUniqueId());
            Entry entry = entries.get(event.player().getUniqueId());
            if (entry != null && entry.server().equalsIgnoreCase(event.server().getName())) {
                entries.remove(event.player().getUniqueId());
            }
        });
    }

    /** The highest priority among the permissions the player holds, 0 for none. */
    public int priority(Player player) {
        int best = 0;
        for (Map.Entry<String, Integer> level : proxy.config().queue().priorities().entrySet()) {
            if (level.getValue() > best && player.hasPermission(level.getKey())) {
                best = level.getValue();
            }
        }
        return best;
    }

    /** Whether a player may join a network that already has {@code online} players. */
    public boolean mayJoinNetwork(Player player, int online) {
        BeaconConfig config = proxy.config();
        int max = config.listener().maxPlayers();
        if (online < max || player.hasPermission("beacon.bypass.full")) {
            return true;
        }
        return online < max + config.queue().reservedSlots() && priority(player) > 0;
    }

    /** Whether {@code player} has to wait for {@code server}. */
    public boolean mustQueue(Player player, BackendServerImpl server) {
        return proxy.config().queue().enabled() && !player.hasPermission(BYPASS) && freeSlots(server) <= 0;
    }

    /** Puts the player in the line of {@code server} (moving them from any other line); returns their position. */
    public int join(Player player, BackendServerImpl server) {
        Entry previous = entries.get(player.getUniqueId());
        if (previous == null || !previous.server().equalsIgnoreCase(server.getName())) {
            entries.put(player.getUniqueId(), new Entry(player.getUniqueId(), server.getName(), priority(player),
                    sequence.incrementAndGet()));
        }
        return position(player).orElse(1);
    }

    public boolean leave(Player player) {
        return entries.remove(player.getUniqueId()) != null;
    }

    /** The server the player waits for. */
    public Optional<String> queuedFor(Player player) {
        return Optional.ofNullable(entries.get(player.getUniqueId())).map(Entry::server);
    }

    /** 1-based place of the player in their line. */
    public Optional<Integer> position(Player player) {
        Entry entry = entries.get(player.getUniqueId());
        if (entry == null) {
            return Optional.empty();
        }
        // Counted, not sorted: a join during a rush asks this for each player, with thousands in line.
        int ahead = 0;
        for (Entry other : entries.values()) {
            if (other != entry && other.server().equalsIgnoreCase(entry.server()) && isAhead(other, entry)) {
                ahead++;
            }
        }
        return Optional.of(ahead + 1);
    }

    /** Whether {@code other} goes before {@code entry}: higher priority first, then who came first. */
    static boolean isAhead(Entry other, Entry entry) {
        return other.priority() != entry.priority() ? other.priority() > entry.priority()
                : other.sequence() < entry.sequence();
    }

    /** Size of each non-empty line, by server. */
    public Map<String, Integer> sizes() {
        Map<String, Integer> sizes = new java.util.TreeMap<>();
        entries.values().forEach(entry -> sizes.merge(entry.server(), 1, Integer::sum));
        return sizes;
    }

    /** Every line in order, by server name in lower case: one pass over the entries, whatever the server count. */
    static Map<String, List<Entry>> lines(java.util.Collection<Entry> entries) {
        Map<String, List<Entry>> lines = new java.util.HashMap<>();
        for (Entry entry : entries) {
            lines.computeIfAbsent(entry.server().toLowerCase(Locale.ROOT), server -> new ArrayList<>()).add(entry);
        }
        for (List<Entry> line : lines.values()) {
            line.sort(Comparator.comparingInt(Entry::priority).reversed().thenComparingLong(Entry::sequence));
        }
        return lines;
    }

    /**
     * Room left on {@code server}: its limit (as the server reports it over the link or to pings) minus its
     * players and those already on their way. Unlimited when the server never said its limit.
     */
    int freeSlots(BackendServerImpl server) {
        int max = server.getHealth().map(health -> health.maxPlayers())
                .orElse(server.getStatus().maxPlayers());
        if (max <= 0) {
            return Integer.MAX_VALUE;
        }
        int players = server.getHealth().map(health -> Math.max(health.players(), server.getPlayers().size()))
                .orElse(Router.players(server));
        long now = System.currentTimeMillis();
        int incoming = 0;
        for (Arrival arrival : arriving.values()) {
            if (arrival.until() > now && arrival.server().equalsIgnoreCase(server.getName())) {
                incoming++;
            }
        }
        return max - players - incoming;
    }

    /** Sends the next players of each line when their server has room, and shows everyone their place. */
    public void tick() {
        long now = System.currentTimeMillis();
        arriving.values().removeIf(arrival -> arrival.until() <= now);
        BeaconConfig.Messages messages = proxy.config().messages();
        for (List<Entry> line : lines(entries.values()).values()) {
            Optional<BackendServerImpl> target = proxy.servers().get(line.getFirst().server());
            if (target.isEmpty()) {
                line.forEach(entry -> entries.remove(entry.player()));
                continue;
            }
            int free = target.get().getStatus().isAvailable() ? freeSlots(target.get()) : 0;
            // Players sent or gone this tick no longer stand ahead of the others.
            int left = 0;
            for (int i = 0; i < line.size(); i++) {
                Entry entry = line.get(i);
                Optional<Player> player = proxy.getPlayer(entry.player());
                if (player.isEmpty()) {
                    entries.remove(entry.player());
                    left++;
                    continue;
                }
                if (free > 0) {
                    free--;
                    left++;
                    entries.remove(entry.player());
                    arriving.put(entry.player(), new Arrival(target.get().getName(), now + ARRIVAL_MILLIS));
                    if (player.get() instanceof ProxiedPlayer proxied) {
                        proxied.connect(target.get(), messages.get("queue-ready", "server", target.get().getName()))
                                .thenAccept(result -> settle(entry, result.status()));
                    }
                } else {
                    player.get().sendTip(messages.get("queue-position", "server", target.get().getName(),
                            "position", Integer.toString(i + 1 - left), "size", Integer.toString(line.size() - left)));
                }
            }
        }
    }

    /**
     * What a send from the line came to. A move that did not start (the server stopped answering, or the
     * player was already being moved) gives the player their place back, at the head of the line as before,
     * and frees the slot held for them; any other outcome ends their wait.
     */
    void settle(Entry entry, ConnectResult.Status status) {
        if (status == ConnectResult.Status.SUCCESS) {
            return;
        }
        arriving.remove(entry.player());
        if (keepsPlace(status) && proxy.getPlayer(entry.player()).isPresent()) {
            entries.putIfAbsent(entry.player(), entry);
        }
    }

    /** Whether a send that ended this way keeps the player in line. */
    static boolean keepsPlace(ConnectResult.Status status) {
        return status == ConnectResult.Status.SERVER_UNREACHABLE || status == ConnectResult.Status.IN_PROGRESS;
    }

    /** The priority levels as they show in /queue, highest first. */
    public String describeLevels() {
        return proxy.config().queue().priorities().entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .map(level -> level.getKey().toLowerCase(Locale.ROOT) + "=" + level.getValue())
                .reduce((a, b) -> a + ", " + b).orElse("none");
    }
}
