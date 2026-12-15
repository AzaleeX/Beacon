package org.pnx.beacon.proxy.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.pnx.beacon.api.event.PostOrder;
import org.pnx.beacon.api.event.player.DisconnectEvent;
import org.pnx.beacon.api.event.player.LoginEvent;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chat of the whole network as it goes through Beacon: network mutes, anti-spam, the word filter, command
 * rate limits, switch cooldowns, who ignores whom for private messages, social spy and the
 * messages shown when a player joins or leaves the network. Mutes and ignore lists live in {@code chat.json}.
 */
public final class ChatManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    /** A network mute; {@code until} is 0 for a permanent one. */
    public record Mute(String name, String reason, String by, long since, long until) {

        public boolean isPermanent() {
            return until == 0;
        }

        boolean expired(long now) {
            return until != 0 && now >= until;
        }
    }

    /** What happens to a chat message. */
    public record Verdict(boolean allowed, String message, String refusal) {

        static Verdict allow(String message) {
            return new Verdict(true, message, null);
        }

        static Verdict refuse(String refusal) {
            return new Verdict(false, null, refusal);
        }
    }

    /** Saved state. */
    private static final class State {
        Map<String, Mute> mutes = new LinkedHashMap<>();
        Map<String, Set<String>> ignores = new LinkedHashMap<>();
        Set<String> noMessages = new HashSet<>();
    }

    /** What a player did lately, forgotten when they leave the network. */
    private static final class Activity {
        long lastChat;
        String lastMessage;
        long commandWindow;
        int commandsInWindow;
        long lastSwitch;

        long last() {
            return Math.max(lastChat, Math.max(commandWindow, lastSwitch));
        }
    }

    private final BeaconProxy proxy;
    private final Path file;
    private final LongSupplier clock;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Map<String, Mute> mutes = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> ignores = new ConcurrentHashMap<>();
    private final Set<String> noMessages = ConcurrentHashMap.newKeySet();
    private final Set<String> spies = ConcurrentHashMap.newKeySet();
    private final Map<String, Activity> activity = new ConcurrentHashMap<>();
    /** Every blocked word in one pattern: a message is scanned once whatever the size of the list. */
    private volatile Pattern filter;
    private volatile List<String> filterSource = List.of();
    private volatile boolean dirty;
    private final Set<String> staffMode = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicLong chatMessages = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong chatRefused = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong commandsRefused = new java.util.concurrent.atomic.AtomicLong();

    private final java.util.function.Supplier<BeaconConfig.Chat> settings;
    private final java.util.function.Supplier<BeaconConfig.Messages> messages;

    public ChatManager(BeaconProxy proxy, Path file) {
        this(proxy, () -> proxy.config().chat(), () -> proxy.config().messages(), file, System::currentTimeMillis);
    }

    ChatManager(BeaconProxy proxy, java.util.function.Supplier<BeaconConfig.Chat> settings,
                java.util.function.Supplier<BeaconConfig.Messages> messages, Path file, LongSupplier clock) {
        this.proxy = proxy;
        this.settings = settings;
        this.messages = messages;
        this.file = file;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ lifecycle

    /** Reads chat.json and listens for players joining and leaving the network. */
    public void start() {
        load();
        proxy.getEventManager().subscribe(null, LoginEvent.class, PostOrder.LAST, event -> {
            if (!event.isCancelled() && !event.isServerSwitch()) {
                onNetworkJoin(event.getPlayer());
            }
        });
        proxy.getEventManager().subscribe(null, DisconnectEvent.class, PostOrder.LAST, event -> {
            if (!event.serverSwitch()) {
                onNetworkLeave(event.player());
            }
        });
    }

    private void onNetworkJoin(Player player) {
        BeaconConfig.Chat settings = settings();
        List<String> lines = settings.welcome().stream().map(line -> fill(line, player)).toList();
        if (!lines.isEmpty() && player instanceof ProxiedPlayer proxied) {
            proxied.sendWhenSpawned(String.join("\n", lines));
        }
        if (!settings.networkJoinMessage().isBlank()) {
            String line = fill(settings.networkJoinMessage(), player);
            proxy.getPlayers().stream().filter(other -> other != player).forEach(other -> other.sendMessage(line));
        }
    }

    private void onNetworkLeave(Player player) {
        activity.remove(key(player.getName()));
        spies.remove(key(player.getName()));
        staffMode.remove(key(player.getName()));
        BeaconConfig.Chat settings = settings();
        if (!settings.networkLeaveMessage().isBlank()) {
            String line = fill(settings.networkLeaveMessage(), player);
            proxy.getPlayers().stream().filter(other -> other != player).forEach(other -> other.sendMessage(line));
        }
    }

    private String fill(String template, Player player) {
        return template.replace("{player}", player.getName())
                .replace("{online}", Integer.toString(proxy.networkPlayerCount()))
                .replace("{max}", Integer.toString(proxy.config().listener().maxPlayers()));
    }

    /** Called every second: expired mutes, saving. */
    public void tick() {
        long now = clock.getAsLong();
        List<String> expired = new ArrayList<>();
        mutes.forEach((name, mute) -> {
            if (mute.expired(now)) {
                expired.add(name);
            }
        });
        for (String name : expired) {
            mutes.remove(name);
            dirty = true;
            proxy.getPlayer(name).ifPresent(player -> player.sendMessage(messages.get().get("unmuted-notice")));
        }
        forgetIdle(now);
        saveIfChanged();
    }

    /**
     * Drops the spam counters nobody needs any more. They were only removed when a player left: one whose
     * last packets were handled after the leave (a command in flight) left an entry for good, and on a
     * busy network they added up. An entry idle past every window it serves (the 30 s repeat check, the
     * switch cooldown) is no longer read.
     */
    void forgetIdle(long now) {
        long keep = Math.max(60_000L, settings().switchCooldownSeconds() * 1000L);
        activity.entrySet().removeIf(entry -> {
            synchronized (entry.getValue()) {
                return now - entry.getValue().last() > keep;
            }
        });
    }

    /** Players whose spam counters are kept; for tests. */
    int trackedActivity() {
        return activity.size();
    }

    // ------------------------------------------------------------------ chat

    /** Checks and filters a chat message of {@code player}. */
    public Verdict chat(Player player, String message) {
        chatMessages.incrementAndGet();
        Verdict verdict = check(player, message);
        if (!verdict.allowed()) {
            chatRefused.incrementAndGet();
        }
        return verdict;
    }

    private Verdict check(Player player, String message) {
        BeaconConfig.Chat settings = settings();
        BeaconConfig.Messages messages = this.messages.get();
        Optional<Mute> mute = muteOf(player.getName());
        if (mute.isPresent()) {
            return Verdict.refuse(muted(mute.get()));
        }
        if (message.length() > settings.maxLength()) {
            return Verdict.refuse(messages.get("chat-too-long", "max", Integer.toString(settings.maxLength())));
        }
        if (player.hasPermission("beacon.chat.bypass")) {
            return Verdict.allow(filter(message));
        }
        Activity recent = activity.computeIfAbsent(key(player.getName()), ignored -> new Activity());
        long now = clock.getAsLong();
        synchronized (recent) {
            if (settings.minIntervalMillis() > 0 && now - recent.lastChat < settings.minIntervalMillis()) {
                return Verdict.refuse(messages.get("chat-too-fast"));
            }
            String normalized = message.trim().toLowerCase(Locale.ROOT);
            if (settings.blockRepeats() && normalized.equals(recent.lastMessage) && now - recent.lastChat < 30_000) {
                return Verdict.refuse(messages.get("chat-repeat"));
            }
            recent.lastChat = now;
            recent.lastMessage = normalized;
        }
        return Verdict.allow(filter(message));
    }

    /** {@code message} with the blocked words masked. */
    public String filter(String message) {
        Pattern pattern = pattern();
        if (pattern == null) {
            return message;
        }
        return pattern.matcher(message).replaceAll(Matcher.quoteReplacement(settings().replacement()));
    }

    private Pattern pattern() {
        List<String> words = settings().blockedWords();
        // The list is replaced, never changed, on a reload: comparing the reference is enough.
        if (words != filterSource) {
            filter = compile(words);
            filterSource = words;
        }
        return filter;
    }

    /** One pattern for {@code words}, the longest first so a word is never cut by a shorter one it contains. */
    static Pattern compile(List<String> words) {
        List<String> sorted = words.stream().filter(word -> !word.isBlank()).distinct()
                .sorted(java.util.Comparator.comparingInt(String::length).reversed()).toList();
        if (sorted.isEmpty()) {
            return null;
        }
        String alternatives = String.join("|", sorted.stream().map(Pattern::quote).toList());
        return Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])(?:" + alternatives + ")(?![\\p{L}\\p{N}])");
    }

    /**
     * Whether {@code player} may send one more command now; counts it. Commands past the per-second limit
     * are dropped, so a client flooding commands cannot make every server run them.
     */
    public boolean allowCommand(Player player) {
        int limit = settings().commandsPerSecond();
        if (limit <= 0 || player.hasPermission("beacon.chat.bypass")) {
            return true;
        }
        Activity recent = activity.computeIfAbsent(key(player.getName()), ignored -> new Activity());
        long now = clock.getAsLong();
        synchronized (recent) {
            if (now - recent.commandWindow >= 1000) {
                recent.commandWindow = now;
                recent.commandsInWindow = 0;
            }
            boolean allowed = ++recent.commandsInWindow <= limit;
            if (!allowed) {
                commandsRefused.incrementAndGet();
            }
            return allowed;
        }
    }

    /** The refusal when a muted player runs one of the muted commands, if they are and it is. */
    public Optional<String> refuseMutedCommand(Player player, String line) {
        Optional<Mute> mute = muteOf(player.getName());
        if (mute.isEmpty()) {
            return Optional.empty();
        }
        String trimmed = line.startsWith("/") ? line.substring(1) : line;
        String name = trimmed.split(" ", 2)[0].toLowerCase(Locale.ROOT);
        int colon = name.indexOf(':');
        if (colon >= 0) {
            name = name.substring(colon + 1); // minecraft:tell
        }
        if (!settings().mutedCommands().contains(name)) {
            return Optional.empty();
        }
        commandsRefused.incrementAndGet();
        return Optional.of(muted(mute.get()));
    }

    /**
     * Seconds {@code player} still has to wait before switching servers again; empty when they may switch,
     * in which case the switch is counted.
     */
    public Optional<Long> switchCooldown(Player player) {
        int cooldown = settings().switchCooldownSeconds();
        if (cooldown <= 0 || player.hasPermission("beacon.chat.bypass")) {
            return Optional.empty();
        }
        Activity recent = activity.computeIfAbsent(key(player.getName()), ignored -> new Activity());
        long now = clock.getAsLong();
        synchronized (recent) {
            long wait = recent.lastSwitch + cooldown * 1000L - now;
            if (wait > 0) {
                return Optional.of(Math.max(1, (wait + 999) / 1000));
            }
            recent.lastSwitch = now;
            return Optional.empty();
        }
    }

    // ------------------------------------------------------------------ mutes

    public Mute mute(String name, Duration duration, String reason, String by) {
        long now = clock.getAsLong();
        Mute mute = new Mute(name, reason, by, now, duration == null ? 0 : now + duration.toMillis());
        mutes.put(key(name), mute);
        // Written by the next tick (within a second), not here: /mute runs on the network thread of
        // the staff member who typed it.
        dirty = true;
        return mute;
    }

    public boolean unmute(String name) {
        boolean removed = mutes.remove(key(name)) != null;
        if (removed) {
            dirty = true;
        }
        return removed;
    }

    public Optional<Mute> muteOf(String name) {
        Mute mute = mutes.get(key(name));
        if (mute == null || mute.expired(clock.getAsLong())) {
            return Optional.empty();
        }
        return Optional.of(mute);
    }

    public List<Mute> mutes() {
        long now = clock.getAsLong();
        return mutes.values().stream().filter(mute -> !mute.expired(now)).toList();
    }

    /** "never", or how long the mute still lasts. */
    public String expiry(Mute mute) {
        return mute.isPermanent() ? "never"
                : "in " + Durations.format(Duration.ofMillis(Math.max(0, mute.until() - clock.getAsLong())));
    }

    private String muted(Mute mute) {
        return messages.get().get("muted", "reason", mute.reason(), "expires", expiry(mute));
    }

    // ------------------------------------------------------------------ private messages

    /** Names one player may ignore at most; each is kept in chat.json. */
    public static final int MAX_IGNORED = 100;
    /** Longest name /ignore takes: gamertags are 16 characters, with a #1234 suffix for new ones. */
    public static final int MAX_NAME_LENGTH = 32;

    /**
     * Toggles whether {@code player} ignores {@code other}; true when they now ignore them.
     *
     * @throws IllegalArgumentException when {@code other} cannot be a player name, or {@code player} already
     *                                  ignores {@link #MAX_IGNORED} names
     */
    public boolean toggleIgnore(String player, String other) {
        if (other.isBlank() || other.length() > MAX_NAME_LENGTH || other.indexOf('§') >= 0) {
            throw new IllegalArgumentException("not a player name");
        }
        boolean[] now = new boolean[1];
        // One atomic step per player: dropping an emptied list apart from the change could lose a name
        // added at the same moment. Names are kept as typed (shown by /ignore list), compared without case.
        ignores.compute(key(player), (ignoredKey, current) -> {
            Set<String> ignored = current == null ? ConcurrentHashMap.newKeySet() : current;
            if (ignored.removeIf(name -> name.equalsIgnoreCase(other))) {
                now[0] = false;
            } else if (ignored.size() >= MAX_IGNORED) {
                throw new IllegalArgumentException("you already ignore " + MAX_IGNORED + " players");
            } else {
                ignored.add(other);
                now[0] = true;
            }
            return ignored.isEmpty() ? null : ignored;
        });
        dirty = true;
        return now[0];
    }

    public Set<String> ignored(String player) {
        return Set.copyOf(ignores.getOrDefault(key(player), Set.of()));
    }

    public boolean ignores(String player, String other) {
        for (String name : ignores.getOrDefault(key(player), Set.of())) {
            if (name.equalsIgnoreCase(other)) {
                return true;
            }
        }
        return false;
    }

    /** Toggles whether {@code player} accepts private messages; true when they now accept them. */
    public boolean toggleMessages(String player) {
        dirty = true;
        if (noMessages.remove(key(player))) {
            return true;
        }
        noMessages.add(key(player));
        return false;
    }

    public boolean acceptsMessages(String player) {
        return !noMessages.contains(key(player));
    }

    /** Toggles social spy; true when it is now on. */
    public boolean toggleSpy(String player) {
        if (spies.remove(key(player))) {
            return false;
        }
        spies.add(key(player));
        return true;
    }

    /** Shows a private message to the staff spying on them, except the two players themselves. */
    public void spy(String from, String to, String message) {
        if (spies.isEmpty()) {
            return;
        }
        String line = messages.get().get("social-spy", "from", from, "to", to, "message", message);
        for (Player player : proxy.getPlayers()) {
            String name = key(player.getName());
            if (spies.contains(name) && !name.equals(key(from)) && !name.equals(key(to))
                    && player.hasPermission("beacon.command.socialspy")) {
                player.sendMessage(line);
            }
        }
    }

    // ------------------------------------------------------------------ staff chat

    /** Toggles staff chat mode, where everything {@code player} says goes to the staff; true when on. */
    public boolean toggleStaffMode(String player) {
        if (staffMode.remove(key(player))) {
            return false;
        }
        staffMode.add(key(player));
        return true;
    }

    /** Whether {@code player}'s chat goes to the staff channel (they still need the permission). */
    public boolean inStaffMode(Player player) {
        return staffMode.contains(key(player.getName())) && player.hasPermission(STAFF_CHAT);
    }

    /** Sends {@code message} of {@code from} (a player or the console) to every staff member. */
    public void staffChat(String from, String server, boolean fromConsole, String message) {
        String line = messages.get().get("staff-chat", "player", from, "server", server, "message", message);
        for (Player player : proxy.getPlayers()) {
            if (player.hasPermission(STAFF_CHAT)) {
                player.sendMessage(line);
            }
        }
        proxy.getConsole().sendMessage(line);
    }

    /** Permission of the staff chat channel. */
    public static final String STAFF_CHAT = "beacon.command.staffchat";

    public long chatMessages() {
        return chatMessages.get();
    }

    public long chatRefused() {
        return chatRefused.get();
    }

    public long commandsRefused() {
        return commandsRefused.get();
    }

    // ------------------------------------------------------------------ storage

    private BeaconConfig.Chat settings() {
        return settings.get();
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    synchronized void load() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            State state = gson.fromJson(Files.readString(file, StandardCharsets.UTF_8), State.class);
            if (state == null) {
                return;
            }
            if (state.mutes != null) {
                state.mutes.forEach((name, mute) -> {
                    if (mute != null && mute.name() != null) {
                        mutes.put(key(name), mute);
                    }
                });
            }
            if (state.ignores != null) {
                state.ignores.forEach((name, list) -> {
                    if (list != null && !list.isEmpty()) {
                        Set<String> set = ConcurrentHashMap.newKeySet();
                        set.addAll(list);
                        ignores.put(key(name), set);
                    }
                });
            }
            if (state.noMessages != null) {
                state.noMessages.forEach(name -> noMessages.add(key(name)));
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Cannot read {}: {}; mutes and ignore lists start empty", file, e.getMessage());
        }
    }

    /** Writes chat.json when something changed. */
    public synchronized void saveIfChanged() {
        if (!dirty) {
            return;
        }
        dirty = false;
        State state = new State();
        state.mutes.putAll(mutes);
        ignores.forEach((name, set) -> state.ignores.put(name, Set.copyOf(set)));
        state.noMessages.addAll(noMessages);
        try {
            Files.createDirectories(file.getParent());
            org.pnx.beacon.proxy.util.AtomicFiles.writeString(file, gson.toJson(state));
        } catch (IOException e) {
            dirty = true;
            LOGGER.error("Cannot save {}: {}", file, e.getMessage());
        }
    }
}
