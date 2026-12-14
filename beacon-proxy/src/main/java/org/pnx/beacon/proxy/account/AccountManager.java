package org.pnx.beacon.proxy.account;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import org.pnx.beacon.api.event.PostOrder;
import org.pnx.beacon.api.event.player.DisconnectEvent;
import org.pnx.beacon.api.event.player.LoginEvent;
import org.pnx.beacon.api.event.player.ServerConnectedEvent;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.session.ProxiedPlayer;
import org.pnx.beacon.proxy.store.SqlDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * Centralised accounts: one record per player for the whole network (names used, first and last visit,
 * play time, last address and server), the network whitelist, and two-factor authentication.
 * <p>
 * A player who must pass two-factor authentication (they turned it on, or hold the configured
 * permission) is <em>locked</em> until they type {@code /2fa <code>}: the proxy blocks their commands
 * and chat, and their server's Beacon-PNX plugin freezes them. Addresses they verified from are trusted
 * for a few days.
 */
public final class AccountManager {

    public static final String WHITELIST_BYPASS = "beacon.whitelist.bypass";
    public static final String FREEZE_CHANNEL = "beacon:freeze";
    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final String ISSUER = "Beacon";

    /** A player's record. Mutable, guarded by the manager. */
    public static final class Account {
        public String name;
        public String xuid;
        public long firstSeen;
        public long lastSeen;
        public String lastAddress;
        public String lastServer;
        public long playtimeSeconds;
        public List<String> previousNames = new ArrayList<>();
        String totpSecret;
        String pendingSecret;
        Map<String, Long> trusted = new HashMap<>();

        public boolean hasTwoFactor() {
            return totpSecret != null;
        }
    }

    private record Whitelist(boolean enabled, List<String> players) {
    }

    private final BeaconProxy proxy;
    private final Path accountsFile;
    private final Path whitelistFile;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    /** Plain (non-pretty) JSON, for the compact rows of the database. */
    private final Gson compact = new Gson();
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();
    private final Set<String> changed = ConcurrentHashMap.newKeySet();
    private SqlDatabase database = SqlDatabase.disabled();
    private final List<String> whitelist = new CopyOnWriteArrayList<>();
    private final Map<UUID, Long> sessions = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private volatile boolean whitelistEnabled;
    /** Told about whitelist changes made here: "on"/"off", or "add"/"remove" and the entry. */
    private volatile BiConsumer<String, String> whitelistChanges = (action, entry) -> {
    };

    public AccountManager(BeaconProxy proxy, Path directory) {
        this.proxy = proxy;
        this.accountsFile = directory.resolve("accounts.json");
        this.whitelistFile = directory.resolve("whitelist.json");
        proxy.getEventManager().subscribe(null, LoginEvent.class, PostOrder.LAST, event -> {
            if (!event.isCancelled() && event.getPlayer() instanceof ProxiedPlayer player) {
                onJoin(player, event.isServerSwitch());
            }
        });
        proxy.getEventManager().subscribe(null, ServerConnectedEvent.class, PostOrder.LAST, this::onServer);
        proxy.getEventManager().subscribe(null, DisconnectEvent.class, PostOrder.LAST, event -> {
            // A server switch reconnects the player: the session goes on.
            if (event.serverSwitch()) {
                return;
            }
            Long start = sessions.remove(event.player().getUniqueId());
            if (start != null) {
                update(event.player(), account -> account.playtimeSeconds += (System.currentTimeMillis() - start) / 1000);
            }
        });
    }

    // ------------------------------------------------------------------ storage

    /** Puts the accounts on SQL; called before {@link #load()}, with the database chosen in config. */
    public void attachDatabase(SqlDatabase database) {
        this.database = database;
    }

    public void load() {
        if (database.enabled()) {
            loadAccountsFromDatabase();
        } else {
            loadAccountsFromFiles();
        }
        try {
            if (Files.exists(whitelistFile)) {
                Whitelist loaded = gson.fromJson(Files.readString(whitelistFile, StandardCharsets.UTF_8), Whitelist.class);
                if (loaded != null) {
                    whitelistEnabled = loaded.enabled();
                    if (loaded.players() != null) {
                        whitelist.addAll(loaded.players());
                    }
                }
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Cannot read the whitelist file: {}", e.getMessage());
        }
        if (whitelistEnabled) {
            LOGGER.warn("The network whitelist is on: {} player(s) may join", whitelist.size());
        }
    }

    private void loadAccountsFromFiles() {
        try {
            if (Files.exists(accountsFile)) {
                Map<String, Account> loaded = gson.fromJson(Files.readString(accountsFile, StandardCharsets.UTF_8),
                        new TypeToken<Map<String, Account>>() {
                        }.getType());
                if (loaded != null) {
                    loaded.forEach((key, account) -> {
                        if (account != null) {
                            repair(account);
                            accounts.putIfAbsent(key, account);
                        }
                    });
                }
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Cannot read {}: {}", accountsFile, e.getMessage());
        }
    }

    /**
     * Reads the accounts from the {@code beacon_accounts} table. When it is empty and the legacy
     * {@code accounts.json} still has content, that file is imported into the database once.
     */
    private void loadAccountsFromDatabase() {
        Map<String, String> rows = database.read("beacon_accounts");
        if (rows.isEmpty() && Files.exists(accountsFile)) {
            loadAccountsFromFiles();
            if (!accounts.isEmpty()) {
                Map<String, String> imported = new HashMap<>();
                accounts.forEach((key, account) -> imported.put(key, compact.toJson(account)));
                database.upsertAll("beacon_accounts", imported);
                LOGGER.info("{} account(s) imported from accounts.json into the database", accounts.size());
            }
            return;
        }
        rows.forEach((key, json) -> {
            try {
                Account account = compact.fromJson(json, Account.class);
                if (account != null) {
                    repair(account);
                    accounts.putIfAbsent(key, account);
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Ignoring a damaged database account row {}: {}", key, e.getMessage());
            }
        });
    }

    private void repair(Account account) {
        if (account.previousNames == null) {
            account.previousNames = new ArrayList<>();
        }
        if (account.trusted == null) {
            account.trusted = new HashMap<>();
        }
    }

    /** One save at a time (the timer's and the final one): an older copy must never land after a newer one. */
    private final Object saveLock = new Object();

    public void saveIfChanged() {
        synchronized (saveLock) {
            if (!dirty.getAndSet(false)) {
                return;
            }
            if (database.enabled()) {
                saveAccountsToDatabase();
                return;
            }
            write(accountsFile, gson.toJson(snapshot()));
        }
    }

    /**
     * Every account as JSON, each one copied under the guard of the mutations: logins and disconnects
     * (which update accounts) wait for one account at most, never for the whole file and its disk write.
     */
    com.google.gson.JsonObject snapshot() {
        com.google.gson.JsonObject all = new com.google.gson.JsonObject();
        for (String key : new java.util.TreeSet<>(accounts.keySet())) {
            Account account = accounts.get(key);
            if (account != null) {
                synchronized (accounts) {
                    all.add(key, gson.toJsonTree(account));
                }
            }
        }
        return all;
    }

    /** Only the accounts touched since the last save are written back, on a single connection. */
    private void saveAccountsToDatabase() {
        Map<String, String> rows = new HashMap<>();
        for (String key : Set.copyOf(changed)) {
            Account account = accounts.get(key);
            if (account != null) {
                // Serialized under the guard that also guards the mutations, never on a half-changed one
                synchronized (accounts) {
                    rows.put(key, compact.toJson(account));
                }
            }
            changed.remove(key);
        }
        database.upsertAll("beacon_accounts", rows);
    }

    private void saveWhitelist() {
        write(whitelistFile, gson.toJson(new Whitelist(whitelistEnabled, List.copyOf(whitelist))));
    }

    private void write(Path file, String json) {
        try {
            org.pnx.beacon.proxy.util.AtomicFiles.writeString(file, json);
        } catch (IOException e) {
            LOGGER.error("Cannot save {}: {}", file, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ accounts

    private static String key(Player player) {
        return player.isAuthenticated() ? "xuid:" + player.getXuid() : "name:" + player.getName().toLowerCase(Locale.ROOT);
    }

    private void update(Player player, java.util.function.Consumer<Account> change) {
        String key = key(player);
        synchronized (accounts) {
            change.accept(accountOf(player, key));
        }
        changed.add(key);
        dirty.set(true);
    }

    /** The account of {@code key}, created for the player when it is their first join. */
    private Account accountOf(Player player, String key) {
        return accounts.computeIfAbsent(key, ignored -> {
            Account account = new Account();
            account.name = player.getName();
            account.xuid = player.isAuthenticated() ? player.getXuid() : null;
            account.firstSeen = System.currentTimeMillis();
            return account;
        });
    }

    /** The account of an online player, or the most recent one that used {@code name}. */
    public Optional<Account> find(String name) {
        Optional<Player> online = proxy.getPlayer(name);
        if (online.isPresent()) {
            return Optional.ofNullable(accounts.get(key(online.get())));
        }
        return accounts.values().stream()
                .filter(account -> account.name.equalsIgnoreCase(name)
                        || account.previousNames.stream().anyMatch(previous -> previous.equalsIgnoreCase(name)))
                .max(java.util.Comparator.comparingLong(account -> account.lastSeen));
    }

    public int size() {
        return accounts.size();
    }

    /** Whether this player joined the network before. */
    public boolean isKnown(Player player) {
        return accounts.containsKey(key(player));
    }

    private void onJoin(ProxiedPlayer player, boolean serverSwitch) {
        sessions.putIfAbsent(player.getUniqueId(), System.currentTimeMillis());
        String address = player.getAddress().getAddress() == null ? player.getAddress().getHostString()
                : player.getAddress().getAddress().getHostAddress();
        update(player, account -> {
            if (!account.name.equals(player.getName())) {
                if (!account.previousNames.contains(account.name)) {
                    account.previousNames.add(account.name);
                }
                LOGGER.info("{} was called {} before", player.getName(), account.name);
                account.name = player.getName();
            }
            account.lastSeen = System.currentTimeMillis();
            account.lastAddress = address;
        });
        if (needsVerification(player, address)) {
            lock(player, serverSwitch);
        }
    }

    private void onServer(ServerConnectedEvent event) {
        update(event.player(), account -> account.lastServer = event.server().getName());
        if (event.player() instanceof ProxiedPlayer player && player.isLocked()) {
            freeze(event.server(), player, true);
            prompt(player);
        }
    }

    // ------------------------------------------------------------------ whitelist

    /** The disconnect message for a player the whitelist keeps out, empty when they may join. */
    public Optional<String> whitelistRefusal(Player player) {
        if (!whitelistEnabled || proxy.getPermissionProvider().hasPermission(player, WHITELIST_BYPASS)) {
            return Optional.empty();
        }
        boolean listed = whitelist.stream().anyMatch(entry -> entry.equalsIgnoreCase(player.getName())
                || (player.isAuthenticated() && entry.equals(player.getXuid())));
        return listed ? Optional.empty() : Optional.of(proxy.config().messages().get("whitelist"));
    }

    public boolean isWhitelistEnabled() {
        return whitelistEnabled;
    }

    public void onWhitelistChange(BiConsumer<String, String> changes) {
        this.whitelistChanges = changes;
    }

    public void setWhitelistEnabled(boolean enabled) {
        applyWhitelist(enabled ? "on" : "off", null);
        whitelistChanges.accept(enabled ? "on" : "off", null);
    }

    public boolean whitelistAdd(String entry) {
        boolean changed = applyWhitelist("add", entry);
        if (changed) {
            whitelistChanges.accept("add", entry);
        }
        return changed;
    }

    public boolean whitelistRemove(String entry) {
        boolean changed = applyWhitelist("remove", entry);
        if (changed) {
            whitelistChanges.accept("remove", entry);
        }
        return changed;
    }

    /** Applies a whitelist change (also those made on another proxy); true when something changed. */
    public boolean applyWhitelist(String action, String entry) {
        boolean changed = switch (action) {
            case "on", "off" -> {
                whitelistEnabled = action.equals("on");
                yield true;
            }
            case "add" -> whitelist.stream().noneMatch(existing -> existing.equalsIgnoreCase(entry)) && whitelist.add(entry);
            case "remove" -> whitelist.removeIf(existing -> existing.equalsIgnoreCase(entry));
            default -> false;
        };
        if (changed) {
            saveWhitelist();
        }
        return changed;
    }

    public List<String> whitelist() {
        return List.copyOf(whitelist);
    }

    // ------------------------------------------------------------------ two-factor authentication

    private boolean mustUseTwoFactor(Player player) {
        String permission = proxy.config().accounts().twoFactorPermission();
        return !permission.isEmpty() && proxy.getPermissionProvider().hasPermission(player, permission);
    }

    private boolean needsVerification(Player player, String address) {
        Account account = accounts.get(key(player));
        boolean enrolled = account != null && account.totpSecret != null;
        if (!enrolled && !mustUseTwoFactor(player)) {
            return false;
        }
        if (!enrolled) {
            return true;
        }
        Long trustedUntil = account.trusted.get(address);
        return trustedUntil == null || trustedUntil < System.currentTimeMillis();
    }

    private void lock(ProxiedPlayer player, boolean serverSwitch) {
        player.setLocked(true);
        if (serverSwitch) {
            return;
        }
        LOGGER.info("{} must pass two-factor authentication", player.getName());
        Duration timeout = Duration.ofSeconds(proxy.config().accounts().verifyTimeoutSeconds());
        proxy.getScheduler().runLater(null, () -> {
            if (player.isConnected() && player.isLocked()) {
                player.disconnect(proxy.config().messages().get("2fa-timeout"));
            }
        }, timeout);
    }

    private void unlock(ProxiedPlayer player) {
        player.setLocked(false);
        String address = player.getAddress().getAddress() == null ? player.getAddress().getHostString()
                : player.getAddress().getAddress().getHostAddress();
        long until = System.currentTimeMillis() + Duration.ofDays(proxy.config().accounts().trustDays()).toMillis();
        update(player, account -> account.trusted.put(address, until));
        player.getCurrentServer().ifPresent(server -> freeze(server, player, false));
        player.sendMessage(proxy.config().messages().get("2fa-verified"));
        LOGGER.info("{} passed two-factor authentication", player.getName());
    }

    private void prompt(ProxiedPlayer player) {
        Account account = accounts.get(key(player));
        boolean enrolled = account != null && account.totpSecret != null;
        player.sendMessage(proxy.config().messages().get(enrolled ? "2fa-prompt" : "2fa-setup-required"));
    }

    private void freeze(BackendServer server, Player player, boolean frozen) {
        JsonObject payload = new JsonObject();
        payload.addProperty("uuid", player.getUniqueId().toString());
        payload.addProperty("frozen", frozen);
        proxy.getMessenger().send(server, FREEZE_CHANNEL, payload.toString());
    }

    /** Checks a code typed by a locked player. */
    public boolean verify(ProxiedPlayer player, String code) {
        Account account = accounts.get(key(player));
        if (account == null || account.totpSecret == null || !Totp.verify(account.totpSecret, code, System.currentTimeMillis())) {
            return false;
        }
        if (player.isLocked()) {
            unlock(player);
        }
        return true;
    }

    /** Starts the setup: returns the secret to type into an authenticator app, and its otpauth link. */
    public String[] beginSetup(Player player) {
        String secret = Totp.newSecret();
        update(player, account -> account.pendingSecret = secret);
        return new String[]{secret, Totp.uri(secret, player.getName(), ISSUER)};
    }

    /** Ends the setup with the first code of the app; two-factor authentication is on from now on. */
    public boolean confirmSetup(ProxiedPlayer player, String code) {
        Account account = accounts.get(key(player));
        if (account == null || account.pendingSecret == null
                || !Totp.verify(account.pendingSecret, code, System.currentTimeMillis())) {
            return false;
        }
        update(player, changed -> {
            changed.totpSecret = changed.pendingSecret;
            changed.pendingSecret = null;
        });
        if (player.isLocked()) {
            unlock(player);
        }
        return true;
    }

    /** Turns two-factor authentication off; refused when the player must use it or the code is wrong. */
    public boolean disable(Player player, String code) {
        Account account = accounts.get(key(player));
        if (account == null || account.totpSecret == null || mustUseTwoFactor(player)
                || !Totp.verify(account.totpSecret, code, System.currentTimeMillis())) {
            return false;
        }
        update(player, changed -> {
            changed.totpSecret = null;
            changed.trusted.clear();
        });
        return true;
    }

    /** Removes the two-factor setup of a player who lost their phone (an operator decides that). */
    public boolean reset(String name) {
        Optional<Account> account = find(name);
        if (account.isEmpty() || account.get().totpSecret == null && account.get().pendingSecret == null) {
            return false;
        }
        synchronized (accounts) {
            account.get().totpSecret = null;
            account.get().pendingSecret = null;
            account.get().trusted.clear();
        }
        accounts.forEach((key, stored) -> {
            if (stored == account.get()) {
                changed.add(key);
            }
        });
        dirty.set(true);
        return true;
    }

    public boolean hasTwoFactor(Player player) {
        Account account = accounts.get(key(player));
        return account != null && account.totpSecret != null;
    }
}
