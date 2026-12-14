package org.pnx.beacon.proxy.security;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.store.SqlDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Network firewall: address and player bans (permanent or timed), an allow list for whitelist mode, and
 * automatic bans for addresses that keep hitting the connection limits. Persisted in {@code firewall.json},
 * or in the {@code beacon_bans} table when SQL storage is on (the file then keeps the allow list only).
 */
public final class Firewall {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    public enum Type {
        ADDRESS,
        PLAYER
    }

    /**
     * @param target    canonical address or range for {@link Type#ADDRESS}, lower-case name for {@link Type#PLAYER}
     * @param xuid      the banned player's XUID when known, so a name change does not lift the ban
     * @param expiresAt epoch milliseconds, 0 for a permanent ban
     */
    public record Ban(Type type, String target, String xuid, String reason, long createdAt, long expiresAt, String by,
                      boolean automatic) {

        public boolean isPermanent() {
            return expiresAt <= 0;
        }

        boolean isExpired(long now) {
            return expiresAt > 0 && now >= expiresAt;
        }

        boolean matches(InetAddress address) {
            return type == Type.ADDRESS && IpRange.parse(target).map(range -> range.contains(address)).orElse(false);
        }

        boolean matches(String name, String xuid) {
            if (type != Type.PLAYER) {
                return false;
            }
            return target.equalsIgnoreCase(name)
                    || (this.xuid != null && !this.xuid.isEmpty() && this.xuid.equals(xuid));
        }
    }

    private record State(List<Ban> bans, List<String> allow) {
    }

    private final Path file;
    private final LongSupplier clock;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Gson compact = new Gson();
    /**
     * Every ban by type and target, oldest first; changed under {@link #lock} only. A ban or unban costs the
     * same with 10 bans or 100 000: a flood bans addresses one after the other, on network threads.
     */
    private final java.util.LinkedHashMap<String, Ban> bans = new java.util.LinkedHashMap<>();
    private final Object lock = new Object();
    private final List<IpRange> allow = new CopyOnWriteArrayList<>();
    /**
     * Bans of single addresses, by address, and the others (ranges, players) in small lists replaced on change:
     * the check done for every new connection never parses a ban and never takes the lock.
     */
    private final Map<InetAddress, Ban> singleIndex = new ConcurrentHashMap<>();
    private volatile List<Map.Entry<IpRange, Ban>> rangeIndex = List.of();
    private volatile List<Ban> playerIndex = List.of();
    /** Writes automatic bans off the caller's thread (a network thread in a flood), in order. */
    private final java.util.concurrent.ExecutorService writer = java.util.concurrent.Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("beacon-firewall-writer").daemon(true).factory());
    private final java.util.concurrent.atomic.AtomicBoolean fileSavePending = new java.util.concurrent.atomic.AtomicBoolean();

    private SqlDatabase database = SqlDatabase.disabled();
    private final Map<InetAddress, Deque<Long>> violations = new ConcurrentHashMap<>();
    /** Told about bans set or lifted by hand here, not about automatic ones nor those from another proxy. */
    private volatile Consumer<Ban> banned = ban -> {
    };
    private volatile Consumer<String> unbanned = target -> {
    };

    public Firewall(Path file) {
        this(file, System::currentTimeMillis);
    }

    Firewall(Path file, LongSupplier clock) {
        this.file = file;
        this.clock = clock;
    }

    /** Puts the bans on SQL; called before {@link #load()}, with the database chosen in config. */
    public void attachDatabase(SqlDatabase database) {
        this.database = database;
    }

    /** Reads {@code firewall.json} if it exists. A damaged file is reported and left untouched. */
    public void load() {
        if (Files.notExists(file)) {
            return;
        }
        try {
            State state = gson.fromJson(Files.readString(file, StandardCharsets.UTF_8), State.class);
            if (state != null) {
                if (state.bans() != null) {
                    synchronized (lock) {
                        state.bans().stream().filter(ban -> ban != null && ban.type() != null && ban.target() != null)
                                .forEach(this::putLocked);
                    }
                }
                if (state.allow() != null) {
                    state.allow().forEach(entry -> IpRange.parse(entry).ifPresent(allow::add));
                }
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Cannot read {}: {}. Fix or delete it; bans are not enforced meanwhile.", file, e.getMessage());
        }
        if (database.enabled()) {
            loadBansFromDatabase();
        }
    }

    /**
     * With a database, the {@code beacon_bans} table holds the bans and {@code firewall.json} keeps
     * only the allow list. When the table is empty and the JSON file had bans, they are imported once.
     */
    private void loadBansFromDatabase() {
        Map<String, String> rows = database.read("beacon_bans");
        if (rows.isEmpty()) {
            List<Ban> fromFile;
            synchronized (lock) {
                fromFile = List.copyOf(bans.values());
            }
            if (!fromFile.isEmpty()) {
                Map<String, String> imported = new HashMap<>();
                fromFile.forEach(ban -> imported.put(rowId(ban), compact.toJson(ban)));
                database.upsertAll("beacon_bans", imported);
                LOGGER.info("{} ban(s) imported from firewall.json into the database", fromFile.size());
            }
            return;
        }
        // The database is the source of truth: anything left from the JSON files is dropped here,
        // or a ban lifted elsewhere (its row deleted) would come back from the stale file.
        synchronized (lock) {
            bans.clear();
            singleIndex.clear();
            rangeIndex = List.of();
            playerIndex = List.of();
        }
        rows.forEach((key, json) -> {
            try {
                Ban ban = compact.fromJson(json, Ban.class);
                if (ban == null || ban.type() == null || ban.target() == null) {
                    LOGGER.warn("Ignoring a damaged database ban row {}", key);
                    return;
                }
                synchronized (lock) {
                    putLocked(ban);
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Ignoring a damaged database ban row {}: {}", key, e.getMessage());
            }
        });
    }

    /** The id of a ban's row: one row per type and target, so replacing a ban is a plain upsert. */
    private static String rowId(Ban ban) {
        return ban.type().name() + ":" + ban.target();
    }

    private void store(Ban ban) {
        database.upsert("beacon_bans", rowId(ban), compact.toJson(ban));
    }

    /**
     * Persists the file copy. With the database on, the bans live in {@code beacon_bans} and the file
     * keeps only the allow list, so its stale bans are never re-read (see {@link #loadBansFromDatabase}).
     */
    private synchronized void save() {
        List<Ban> fileBans;
        synchronized (lock) {
            fileBans = database.enabled() ? List.of() : List.copyOf(bans.values());
        }
        State state = new State(fileBans, allow.stream().map(IpRange::toString).toList());
        try {
            org.pnx.beacon.proxy.util.AtomicFiles.writeString(file, gson.toJson(state));
        } catch (IOException e) {
            LOGGER.error("Cannot save {}: {}", file, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ checks

    public Optional<Ban> findBan(InetAddress address) {
        long now = clock.getAsLong();
        Ban exact = singleIndex.get(address);
        if (exact != null && !exact.isExpired(now)) {
            return Optional.of(exact);
        }
        for (Map.Entry<IpRange, Ban> entry : rangeIndex) {
            if (!entry.getValue().isExpired(now) && entry.getKey().contains(address)) {
                return Optional.of(entry.getValue());
            }
        }
        return Optional.empty();
    }

    private static String key(Type type, String target) {
        return type.name() + ":" + target.toLowerCase(Locale.ROOT);
    }

    /** Adds or replaces (as the newest) a ban, and indexes it. Under {@link #lock}. */
    private void putLocked(Ban ban) {
        String key = key(ban.type(), ban.target());
        Ban previous = bans.remove(key);
        if (previous != null) {
            unindex(previous);
        }
        bans.put(key, ban);
        index(ban);
    }

    /** Removes the ban of that key, if any. Under {@link #lock}. */
    private Ban removeLocked(String key) {
        Ban removed = bans.remove(key);
        if (removed != null) {
            unindex(removed);
        }
        return removed;
    }

    private void index(Ban ban) {
        if (ban.type() != Type.ADDRESS) {
            List<Ban> players = new ArrayList<>(playerIndex);
            players.add(ban);
            playerIndex = List.copyOf(players);
            return;
        }
        IpRange.parse(ban.target()).ifPresent(range -> {
            InetAddress single = singleAddress(range);
            if (single != null) {
                singleIndex.put(single, ban);
            } else {
                List<Map.Entry<IpRange, Ban>> ranges = new ArrayList<>(rangeIndex);
                ranges.add(Map.entry(range, ban));
                rangeIndex = List.copyOf(ranges);
            }
        });
    }

    private void unindex(Ban ban) {
        if (ban.type() != Type.ADDRESS) {
            playerIndex = playerIndex.stream().filter(other -> other != ban).toList();
            return;
        }
        IpRange.parse(ban.target()).ifPresent(range -> {
            InetAddress single = singleAddress(range);
            if (single != null) {
                singleIndex.remove(single, ban);
            } else {
                rangeIndex = rangeIndex.stream().filter(entry -> entry.getValue() != ban).toList();
            }
        });
    }

    /** The address of a range of one address, null for a wider range. */
    private static InetAddress singleAddress(IpRange range) {
        if (range.prefix() != range.network().length * 8) {
            return null;
        }
        try {
            return InetAddress.getByAddress(range.network());
        } catch (java.net.UnknownHostException e) {
            return null;
        }
    }

    /** Number of bans, expired ones included until the next cleanup. */
    int size() {
        synchronized (lock) {
            return bans.size();
        }
    }

    /** Waits for the changes already handed to the writer to be on disk (and in the database). */
    public void flush() {
        try {
            writer.submit(() -> { }).get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // Closed: every write since runs on the caller.
        } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e) {
            LOGGER.warn("Some firewall changes were not saved in time");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Writes what is pending and stops the writer; called when Beacon stops. Later changes are written at once. */
    public void close() {
        flush();
        writer.shutdown();
    }

    public Optional<Ban> findBan(String name, String xuid) {
        long now = clock.getAsLong();
        // Only the player bans: a flood can leave thousands of address bans, none of which matter here.
        for (Ban ban : playerIndex) {
            if (!ban.isExpired(now) && ban.matches(name, xuid)) {
                return Optional.of(ban);
            }
        }
        return Optional.empty();
    }

    /** Whether {@code address} is on the allow list (whitelist mode). */
    public boolean isAllowed(InetAddress address) {
        for (IpRange range : allow) {
            if (range.contains(address)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ changes

    /** Bans an address or range; {@code duration} null means permanent. Replaces a ban of the same target. */
    public Ban banAddress(IpRange range, Duration duration, String reason, String by, boolean automatic) {
        return add(new Ban(Type.ADDRESS, range.toString(), null, reason, clock.getAsLong(), expiry(duration), by, automatic));
    }

    public Ban banPlayer(String name, String xuid, Duration duration, String reason, String by) {
        return add(new Ban(Type.PLAYER, name.toLowerCase(Locale.ROOT), xuid, reason, clock.getAsLong(),
                expiry(duration), by, false));
    }

    private Ban add(Ban ban) {
        apply(ban);
        if (!ban.automatic()) {
            banned.accept(ban);
        }
        return ban;
    }

    /** Adds a ban made elsewhere (another proxy of the cluster), without telling anyone. */
    public void apply(Ban ban) {
        synchronized (lock) {
            putLocked(ban);
        }
        saveLater();
        if (database.enabled()) {
            submit(() -> store(ban));
        }
    }

    /**
     * Writes the file behind the caller, once for a burst of changes. Bans come from the network threads
     * (a flood, a /ban typed in game) and a file or database write there would freeze every player on it.
     * One writer thread keeps the changes in order; {@link #flush()} waits for it on shutdown.
     */
    private void saveLater() {
        if (fileSavePending.compareAndSet(false, true)) {
            submit(() -> {
                fileSavePending.set(false);
                save();
            });
        }
    }

    private void submit(Runnable write) {
        try {
            writer.execute(write);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // Stopping: write it here rather than lose it.
            write.run();
        }
    }

    public void onChange(Consumer<Ban> banned, Consumer<String> unbanned) {
        this.banned = banned;
        this.unbanned = unbanned;
    }

    private long expiry(Duration duration) {
        return duration == null ? 0 : clock.getAsLong() + duration.toMillis();
    }

    /** Lifts the ban on an address, range or player name. */
    public boolean unban(String target) {
        boolean removed = unbanQuietly(target);
        if (removed) {
            unbanned.accept(target);
        }
        return removed;
    }

    /** Lifts a ban without telling anyone (it was lifted on another proxy). */
    public boolean unbanQuietly(String target) {
        String canonical = IpRange.parse(target).map(IpRange::toString).orElse(target);
        List<Ban> removed = new ArrayList<>();
        synchronized (lock) {
            for (Type type : Type.values()) {
                Ban ban = removeLocked(key(type, canonical));
                if (ban != null) {
                    removed.add(ban);
                }
            }
        }
        if (removed.isEmpty()) {
            return false;
        }
        saveLater();
        if (database.enabled()) {
            List<String> rows = removed.stream().map(Firewall::rowId).toList();
            submit(() -> database.deleteAll("beacon_bans", rows));
        }
        return true;
    }

    /** Active bans, oldest first. */
    public List<Ban> bans() {
        long now = clock.getAsLong();
        synchronized (lock) {
            return bans.values().stream().filter(ban -> !ban.isExpired(now)).toList();
        }
    }

    public boolean allow(IpRange range) {
        if (allow.contains(range)) {
            return false;
        }
        allow.add(range);
        saveLater();
        return true;
    }

    public boolean disallow(IpRange range) {
        boolean removed = allow.remove(range);
        if (removed) {
            saveLater();
        }
        return removed;
    }

    public List<IpRange> allowList() {
        return List.copyOf(allow);
    }

    /**
     * Counts a limit hit by {@code address}. Once it reaches the configured number within the window, the
     * address is banned for a while and the new ban is returned. Loopback is never banned automatically.
     */
    public Optional<Ban> recordViolation(InetAddress address, BeaconConfig.Firewall settings) {
        if (!settings.autoBan() || address.isLoopbackAddress()) {
            return Optional.empty();
        }
        long now = clock.getAsLong();
        long windowStart = now - settings.windowSeconds() * 1000L;
        Deque<Long> hits = violations.computeIfAbsent(address, ignored -> new ArrayDeque<>());
        synchronized (hits) {
            while (!hits.isEmpty() && hits.peekFirst() < windowStart) {
                hits.pollFirst();
            }
            hits.addLast(now);
            if (hits.size() < settings.violations()) {
                return Optional.empty();
            }
            hits.clear();
        }
        Ban ban = banAddress(IpRange.of(address), Duration.ofSeconds(settings.banSeconds()),
                "Too many connections", "Firewall", true);
        LOGGER.warn("Banned {} for {} s: too many connection attempts", address.getHostAddress(), settings.banSeconds());
        return Optional.of(ban);
    }

    /** Drops expired bans and stale counters. */
    public void cleanup(BeaconConfig.Firewall settings) {
        long now = clock.getAsLong();
        List<Ban> expired = new ArrayList<>();
        synchronized (lock) {
            // Only the expired ones are copied: the whole list can hold many thousand bans.
            for (Ban ban : bans.values()) {
                if (ban.isExpired(now)) {
                    expired.add(ban);
                }
            }
            for (Ban ban : expired) {
                removeLocked(key(ban.type(), ban.target()));
            }
        }
        if (!expired.isEmpty()) {
            saveLater();
            if (database.enabled()) {
                List<String> rows = expired.stream().map(Firewall::rowId).toList();
                submit(() -> database.deleteAll("beacon_bans", rows));
            }
        }
        long windowStart = now - settings.windowSeconds() * 1000L;
        violations.values().removeIf(hits -> {
            synchronized (hits) {
                return hits.isEmpty() || hits.peekLast() < windowStart;
            }
        });
    }
}
