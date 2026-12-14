package org.pnx.beacon.pnx;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.pnx.beacon.forwarding.LinkAuth;
import org.powernukkitx.Server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * This server's end of the Beacon link: a TCP connection to the proxy that reports the server's health,
 * carries messages between plugins, keeps a copy of the network's shared data and runs console commands
 * the proxy sends. It reconnects by itself whenever the proxy restarts.
 * <p>
 * Plugins get it with {@link BeaconPnxPlugin#getLink()} and listen to {@link BeaconMessageEvent} and
 * {@link BeaconDataEvent}.
 */
public final class BeaconLink {

    /** Messages waiting for Beacon, at most; past it the link is reset instead of growing. */
    private static final int OUTBOX_LIMIT = 10_000;
    private static final long HEALTH_SECONDS = 2;
    private static final String FREEZE_CHANNEL = "beacon:freeze";
    /** The proxy moves this player to another server: their quit is a switch, not a leave. */
    private static final String SWITCH_CHANNEL = "beacon:switch";
    private static final long MAX_RETRY_SECONDS = 30;

    private final BeaconPnxPlugin plugin;
    private final InetSocketAddress address;
    private final Gson gson = new Gson();
    private final Map<String, String> data = new ConcurrentHashMap<>();
    private final ScheduledExecutorService health = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("beacon-link-health").daemon().factory());
    private volatile boolean running = true;
    private volatile Socket socket;
    private volatile Writer writer;
    /**
     * Messages on their way to Beacon, written by the link's own thread: a plugin calling this API on the
     * main thread never waits on the network, even when Beacon stops reading.
     */
    private final java.util.concurrent.BlockingQueue<String> outbox =
            new java.util.concurrent.LinkedBlockingQueue<>(OUTBOX_LIMIT);
    private volatile String linkedAs;
    /** The forwarding secret; filled in by the pair flow when this server starts without one. */
    private volatile byte[] secret;
    /** This server's name in Beacon's list; updated when the proxy names a paired server. */
    private volatile String serverName;
    /** The nonce of the challenge that is being answered, so a pair can say hello afterwards. */
    private volatile String pendingNonce;
    private Thread thread;

    BeaconLink(BeaconPnxPlugin plugin, InetSocketAddress address, String serverName, byte[] secret) {
        this.plugin = plugin;
        this.address = address;
        this.serverName = serverName;
        this.secret = secret;
    }

    void start() {
        thread = Thread.ofVirtual().name("beacon-link").start(this::run);
        health.scheduleAtFixedRate(this::reportHealth, HEALTH_SECONDS, HEALTH_SECONDS, TimeUnit.SECONDS);
    }

    void stop() {
        running = false;
        health.shutdownNow();
        // Messages plugins sent while disabling still leave, if Beacon reads them within half a second.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
        while (writer != null && !outbox.isEmpty() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        closeSocket();
        if (thread != null) {
            thread.interrupt();
        }
    }

    // ------------------------------------------------------------------ API for plugins

    /** Whether the proxy accepted this server. */
    public boolean isConnected() {
        return linkedAs != null;
    }

    /** This server's name in Beacon's config.yml, once connected. */
    public Optional<String> getServerName() {
        return Optional.ofNullable(linkedAs);
    }

    /** Sends a message to the proxy's plugins ({@code ServerMessageEvent}). */
    public boolean send(String channel, String payload) {
        return sendTo("proxy", channel, payload);
    }

    /** Sends a message to the server called {@code server}, through the proxy. */
    public boolean sendTo(String server, String channel, String payload) {
        JsonObject message = message("message");
        message.addProperty("channel", channel);
        message.addProperty("payload", payload);
        message.addProperty("target", server);
        return write(message);
    }

    /** Sends a message to the proxy and to every other linked server. */
    public boolean broadcast(String channel, String payload) {
        return sendTo("*", channel, payload);
    }

    /** A value of the network's shared data, from this server's up-to-date copy. */
    public Optional<String> getData(String key) {
        return Optional.ofNullable(data.get(key));
    }

    /** Every shared value whose key starts with {@code prefix}. */
    public Map<String, String> getDataEntries(String prefix) {
        Map<String, String> result = new TreeMap<>();
        data.forEach((key, value) -> {
            if (key.startsWith(prefix)) {
                result.put(key, value);
            }
        });
        return Collections.unmodifiableMap(result);
    }

    /** Changes a shared value for the whole network; null removes it. False when the proxy is not reachable. */
    public boolean setData(String key, String value) {
        JsonObject message = message("data_set");
        message.addProperty("key", key);
        message.addProperty("value", value);
        return write(message);
    }

    // ------------------------------------------------------------------ connection

    private void run() {
        long retry = 1;
        while (running) {
            Thread sender = null;
            try (Socket connection = new Socket()) {
                // Resolved on every attempt: the proxy's address may change while this server runs.
                connection.connect(new InetSocketAddress(address.getHostString(), address.getPort()), 5_000);
                connection.setTcpNoDelay(true);
                connection.setKeepAlive(true);
                socket = connection;
                BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
                Writer out = new OutputStreamWriter(connection.getOutputStream(), StandardCharsets.UTF_8);
                outbox.clear(); // Nothing stale from a previous link.
                pendingNonce = null; // No challenge on this connection yet: health waits for it.
                writer = out;
                sender = Thread.ofVirtual().name("beacon-link-out").start(() -> sendLoop(out));
                String line;
                while (running && (line = reader.readLine()) != null) {
                    if (handle(line)) {
                        retry = 1;
                    }
                }
            } catch (IOException e) {
                if (running && retry == 1) {
                    plugin.getLogger().warning("Beacon link to " + address + " is down (" + e.getMessage()
                            + "); retrying in the background");
                }
            } finally {
                if (linkedAs != null) {
                    plugin.getLogger().warning("Lost the Beacon link; reconnecting");
                }
                linkedAs = null;
                writer = null;
                socket = null;
                if (sender != null) {
                    sender.interrupt();
                }
            }
            if (!running) {
                return;
            }
            try {
                Thread.sleep(TimeUnit.SECONDS.toMillis(retry));
            } catch (InterruptedException e) {
                return;
            }
            retry = Math.min(MAX_RETRY_SECONDS, retry * 2);
        }
    }

    /** Handles one message; true once the proxy welcomed this server. */
    private boolean handle(String line) {
        JsonObject json;
        try {
            JsonElement parsed = JsonParser.parseString(line);
            if (!parsed.isJsonObject()) {
                return false;
            }
            json = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            return false;
        }
        String type = string(json, "type");
        switch (type == null ? "" : type) {
            case "challenge" -> {
                pendingNonce = string(json, "nonce");
                if (secret == null || secret.length == 0) {
                    // No shared secret yet: ask the proxy to pair this server.
                    JsonObject pair = message("pairing");
                    pair.addProperty("name", serverName);
                    int port = Server.getInstance().getPort();
                    pair.addProperty("port", port);
                    // Lets the proxy spot servers of different builds, which a fast switch cannot join.
                    Server pnx = Server.getInstance();
                    pair.addProperty("software", pnx.getName() + " " + pnx.getNukkitVersion()
                            + " (" + pnx.getGitCommit() + ")");
                    write(pair);
                } else {
                    sendHello(serverName, pendingNonce);
                }
            }
            case "pair_pending" -> {
                String id = string(json, "id");
                plugin.getLogger().warning("The proxy has this server's pairing request" + (id == null ? "" : " id "
                        + id) + ": ask its operator to run 'pair accept" + (id == null ? "" : " " + id)
                        + "' on the proxy console within 30 seconds");
            }
            case "pair_denied" -> {
                plugin.onPairingDenied();
                running = false;
                closeSocket();
            }
            case "paired" -> {
                String secret = string(json, "secret");
                String name = string(json, "server");
                if (secret == null || name == null || name.isBlank()) {
                    plugin.getLogger().warning("The proxy answered the pairing request without a usable secret; "
                            + "the link is disabled until this server restarts");
                    running = false;
                    return false;
                }
                if (pendingNonce == null) {
                    // Never happens when the pair flow is respected, but be defensive.
                    return false;
                }
                plugin.onPaired(secret, name);
                this.secret = secret.getBytes(StandardCharsets.UTF_8);
                this.serverName = name;
                sendHello(name, pendingNonce);
            }
            case "welcome" -> {
                linkedAs = string(json, "server");
                data.clear();
                JsonElement snapshot = json.get("data");
                if (snapshot != null && snapshot.isJsonObject()) {
                    snapshot.getAsJsonObject().entrySet().forEach(entry -> {
                        if (entry.getValue().isJsonPrimitive()) {
                            data.put(entry.getKey(), entry.getValue().getAsString());
                        }
                    });
                }
                plugin.getLogger().info("Linked to the proxy as " + linkedAs);
                watchHeartbeat(json);
                reportHealth();
                return true;
            }
            case "error" -> plugin.getLogger().error("The proxy refused the Beacon link: " + string(json, "message"));
            case "message" -> {
                String channel = string(json, "channel");
                String payload = string(json, "payload");
                String from = string(json, "from");
                if (FREEZE_CHANNEL.equals(channel) && payload != null) {
                    freeze(payload);
                } else if (SWITCH_CHANNEL.equals(channel) && payload != null) {
                    try {
                        // Noted right away, not on the main thread: the quit may be processed before it.
                        String notice = payload.trim();
                        if (notice.startsWith("-")) {
                            plugin.unmarkSwitching(java.util.UUID.fromString(notice.substring(1)));
                        } else {
                            plugin.markSwitching(java.util.UUID.fromString(notice));
                        }
                    } catch (IllegalArgumentException e) {
                        plugin.getLogger().warning("Ignored a malformed switch notice: " + payload);
                    }
                } else if (channel != null && payload != null) {
                    onMainThread(() -> Server.getInstance().getPluginManager()
                            .callEvent(new BeaconMessageEvent(from == null ? "proxy" : from, channel, payload)));
                }
            }
            case "data_update" -> {
                String key = string(json, "key");
                String value = string(json, "value");
                if (key != null) {
                    if (value == null) {
                        data.remove(key);
                    } else {
                        data.put(key, value);
                    }
                    onMainThread(() -> Server.getInstance().getPluginManager().callEvent(new BeaconDataEvent(key, value)));
                }
            }
            case "command" -> {
                String command = string(json, "command");
                if (command != null && !command.isBlank()) {
                    plugin.getLogger().info("Running a command sent by the proxy: " + command);
                    onMainThread(() -> {
                        try {
                            Server.getInstance().executeCommand(Server.getInstance().getConsoleSender(), command);
                        } catch (Exception e) {
                            plugin.getLogger().warning("The command sent by the proxy failed: " + command, e);
                        }
                    });
                }
            }
            case "ping" -> {
                // The proxy is alive; reading it is enough to reset the read timeout.
            }
            default -> {
                // Messages of a newer proxy are ignored.
            }
        }
        return false;
    }

    /** The hello that proves this server knows the forwarding secret. */
    private void sendHello(String name, String nonce) {
        int port = Server.getInstance().getPort();
        JsonObject hello = message("hello");
        hello.addProperty("server", name);
        hello.addProperty("port", port);
        // Lets the proxy spot servers of different builds, which a fast switch cannot join.
        Server pnx = Server.getInstance();
        hello.addProperty("software", pnx.getName() + " " + pnx.getNukkitVersion()
                + " (" + pnx.getGitCommit() + ")");
        hello.addProperty("answer", LinkAuth.answer(secret, nonce, name, port));
        write(hello);
    }

    /** The proxy (un)freezes a player who has not passed two-factor authentication yet. */
    private void freeze(String payload) {
        try {
            JsonObject json = JsonParser.parseString(payload).getAsJsonObject();
            java.util.UUID player = java.util.UUID.fromString(json.get("uuid").getAsString());
            boolean frozen = json.get("frozen").getAsBoolean();
            onMainThread(() -> plugin.setFrozen(player, frozen));
        } catch (RuntimeException e) {
            plugin.getLogger().warning("Ignored a malformed freeze request: " + e.getMessage());
        }
    }

    private void reportHealth() {
        // Also sent before the proxy welcomes this server: while a pairing request is in the hands of
        // its operator, this is what keeps the link connection from going idle and being closed. Never
        // before the proxy's challenge, though: a report must not reach it ahead of the hello.
        if (linkedAs == null && pendingNonce == null) {
            return;
        }
        try {
            Server server = Server.getInstance();
            Runtime runtime = Runtime.getRuntime();
            JsonObject report = message("health");
            report.addProperty("tps", server.getTicksPerSecondAverage());
            report.addProperty("tickUsage", server.getTickUsageAverage());
            report.addProperty("memoryUsed", runtime.totalMemory() - runtime.freeMemory());
            report.addProperty("memoryMax", runtime.maxMemory());
            report.addProperty("players", server.getOnlinePlayers().size());
            report.addProperty("maxPlayers", server.getMaxPlayers());
            write(report);
        } catch (RuntimeException e) {
            plugin.getLogger().warning("Cannot report the server's health", e);
        }
    }

    /**
     * A proxy that announces a heartbeat sends something every few seconds: a link silent for four beats is
     * dead (the proxy's host vanished without closing it), and reading it times out so this server
     * reconnects. Older proxies send nothing while idle, so no timeout applies to them.
     */
    private void watchHeartbeat(JsonObject welcome) {
        JsonElement beat = welcome.get("heartbeat");
        Socket current = socket;
        if (beat == null || !beat.isJsonPrimitive() || current == null) {
            return;
        }
        try {
            int seconds = beat.getAsInt();
            if (seconds > 0) {
                current.setSoTimeout((int) Math.min(Integer.MAX_VALUE, TimeUnit.SECONDS.toMillis(seconds * 4L)));
            }
        } catch (NumberFormatException | java.net.SocketException e) {
            // Not a number, or the socket just closed: the link goes on as before.
        }
    }

    /** Queues a message for Beacon; false when the link is down (or Beacon fell too far behind). */
    private boolean write(JsonObject message) {
        if (writer == null) {
            return false;
        }
        if (!outbox.offer(gson.toJson(message))) {
            plugin.getLogger().warning("Beacon does not keep up with the link (" + OUTBOX_LIMIT
                    + " messages waiting); reconnecting");
            closeSocket();
            return false;
        }
        return true;
    }

    private void sendLoop(Writer out) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                out.write(outbox.take());
                out.write('\n');
                // Several queued messages leave in one write.
                if (outbox.isEmpty()) {
                    out.flush();
                }
            }
        } catch (InterruptedException e) {
            // The link closed.
        } catch (IOException e) {
            closeSocket();
        }
    }

    private void closeSocket() {
        Socket current = socket;
        if (current != null) {
            try {
                current.close();
            } catch (IOException ignored) {
                // Closing anyway.
            }
        }
    }

    private void onMainThread(Runnable task) {
        Server.getInstance().getScheduler().scheduleTask(plugin, task);
    }

    private static JsonObject message(String type) {
        JsonObject message = new JsonObject();
        message.addProperty("type", type);
        return message;
    }

    private static String string(JsonObject json, String key) {
        JsonElement value = json.get(key);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive() ? null : value.getAsString();
    }
}
