package org.pnx.beacon.proxy.cluster;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.security.Firewall;
import org.pnx.beacon.proxy.security.Moderation;
import org.pnx.beacon.proxy.session.ProxiedPlayer;
import org.pnx.beacon.proxy.session.TransferTickets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Multi-proxy cluster: several Beacon proxies in front of the same servers act as one network.
 * <p>
 * Every proxy listens for its peers and connects to each of them; messages are JSON lines, accepted only
 * after a challenge proving the peer knows the shared cluster secret. Proxies share their player lists
 * (network-wide player count, /glist, /find, /send and /gkick reach players on other proxies), kick
 * duplicate logins, and copy bans, maintenance, alerts, the whitelist, shared data and server-switch
 * tickets to each other. A change received from a peer is applied locally and never sent on, so nothing
 * loops.
 */
public final class ClusterManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final Duration STATE_EVERY = Duration.ofSeconds(2);
    private static final long NODE_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_LINE = 1024 * 1024;
    /** Messages waiting for a slow peer, at most; past it the link is reset rather than using memory. */
    private static final int OUTBOX_LIMIT = 10_000;
    /** Connections from other proxies (and anyone reaching the port) open at once. */
    static final int MAX_INBOUND = 64;
    /** Refusals are caused by whoever reaches the port: limited, so a scan or a flood cannot fill the log. */
    private static final org.pnx.beacon.proxy.util.LogLimiter REFUSALS = new org.pnx.beacon.proxy.util.LogLimiter(10);
    private final java.util.concurrent.atomic.AtomicInteger inboundCount = new java.util.concurrent.atomic.AtomicInteger();

    /** A player connected to another proxy. */
    public record RemotePlayer(String name, UUID uuid, String xuid, String server, String proxy) {
    }

    /** Another proxy, as it last described itself. */
    public record Node(String name, String address, List<RemotePlayer> players, int maxPlayers, long seenMillis) {
    }

    private final BeaconProxy proxy;
    private final Gson gson = new Gson();
    private final Map<String, Node> nodes = new ConcurrentHashMap<>();
    private final Map<String, Peer> peers = new ConcurrentHashMap<>();
    private volatile BeaconConfig.Cluster settings;
    private volatile ServerSocket listener;
    private volatile boolean running;

    public ClusterManager(BeaconProxy proxy) {
        this.proxy = proxy;
    }

    public boolean isEnabled() {
        return running;
    }

    public void start(BeaconConfig.Cluster settings) throws IOException {
        this.settings = settings;
        ServerSocket socket = new ServerSocket();
        socket.bind(new InetSocketAddress(settings.host(), settings.port()));
        listener = socket;
        running = true;
        Thread.ofVirtual().name("beacon-cluster-accept").start(this::acceptLoop);
        for (String address : settings.peers()) {
            Peer peer = new Peer(address);
            peers.put(address, peer);
            Thread.ofVirtual().name("beacon-cluster-" + address).start(peer::run);
        }
        hook();
        proxy.getScheduler().repeat(null, this::tick, STATE_EVERY, STATE_EVERY);
        LOGGER.info("Cluster node {} listening on {}:{} ({} peer(s))", settings.name(), settings.host(), settings.port(),
                settings.peers().size());
    }

    public void stop() {
        running = false;
        try {
            ServerSocket socket = listener;
            if (socket != null) {
                socket.close();
            }
        } catch (IOException ignored) {
            // Closing anyway.
        }
        peers.values().forEach(Peer::close);
    }

    /** Copies local changes to the other proxies. */
    private void hook() {
        proxy.firewall().onChange(ban -> {
            JsonObject message = message("ban");
            message.add("ban", gson.toJsonTree(ban));
            broadcast(message);
        }, target -> {
            JsonObject message = message("unban");
            message.addProperty("target", target);
            broadcast(message);
        });
        proxy.maintenance().onChange((target, enabled) -> {
            JsonObject message = message("maintenance");
            message.addProperty("target", target);
            message.addProperty("enabled", enabled);
            broadcast(message);
        });
        proxy.accounts().onWhitelistChange((action, entry) -> {
            JsonObject message = message("whitelist");
            message.addProperty("action", action);
            message.addProperty("entry", entry);
            broadcast(message);
        });
        proxy.getSharedData().onLocalChange((key, value) -> {
            JsonObject message = message("data");
            message.addProperty("key", key);
            message.addProperty("value", value);
            broadcast(message);
        });
        proxy.tickets().onIssue((key, ticket) -> {
            JsonObject message = message("ticket");
            message.addProperty("key", key);
            message.add("ticket", gson.toJsonTree(ticket));
            broadcast(message);
        });
    }

    // ------------------------------------------------------------------ what the rest of the proxy uses

    /** Players on every proxy of the cluster, this one included. */
    public int networkPlayerCount() {
        // Asked on every server-list ping: counts without copying any list.
        long now = System.currentTimeMillis();
        int remote = 0;
        for (Node node : nodes.values()) {
            if (now - node.seenMillis() < NODE_TIMEOUT_MILLIS) {
                remote += node.players().size();
            }
        }
        return proxy.getPlayerCount() + remote;
    }

    public List<RemotePlayer> remotePlayers() {
        List<RemotePlayer> players = new ArrayList<>();
        liveNodes().forEach(node -> players.addAll(node.players()));
        return players;
    }

    public Optional<RemotePlayer> findRemote(String name) {
        return remotePlayers().stream().filter(player -> player.name().equalsIgnoreCase(name)).findFirst();
    }

    /** The other proxies heard from recently, by name. */
    public List<Node> liveNodes() {
        long now = System.currentTimeMillis();
        return nodes.values().stream().filter(node -> now - node.seenMillis() < NODE_TIMEOUT_MILLIS)
                .sorted(Comparator.comparing(Node::name)).toList();
    }

    /** Whether the peer at {@code address} accepted this proxy. */
    public Map<String, Boolean> peerLinks() {
        Map<String, Boolean> links = new java.util.TreeMap<>();
        peers.forEach((address, peer) -> links.put(address, peer.connected()));
        return links;
    }

    /** Tells every proxy that a player just logged in here, so an older session elsewhere is closed. */
    public void announceLogin(Player player) {
        JsonObject message = message("login");
        message.addProperty("uuid", player.getUniqueId().toString());
        message.addProperty("name", player.getName());
        message.addProperty("xuid", player.isAuthenticated() ? player.getXuid() : "");
        broadcast(message);
    }

    public void alert(String text) {
        JsonObject message = message("alert");
        message.addProperty("message", text);
        broadcast(message);
    }

    /** Disconnects a player connected to another proxy. */
    public boolean kickRemote(String name, String reason) {
        if (findRemote(name).isEmpty()) {
            return false;
        }
        JsonObject message = message("kick");
        message.addProperty("player", name);
        message.addProperty("reason", reason);
        broadcast(message);
        return true;
    }

    /** Moves a player connected to another proxy. */
    public boolean sendRemote(String name, String server) {
        if (findRemote(name).isEmpty()) {
            return false;
        }
        JsonObject message = message("send");
        message.addProperty("player", name);
        message.addProperty("server", server);
        broadcast(message);
        return true;
    }

    // ------------------------------------------------------------------ messages from peers

    private void handle(String from, JsonObject json) {
        String type = string(json, "type");
        switch (type == null ? "" : type) {
            case "state" -> {
                List<RemotePlayer> players = new ArrayList<>();
                JsonElement list = json.get("players");
                if (list != null && list.isJsonArray()) {
                    for (JsonElement element : list.getAsJsonArray()) {
                        JsonObject player = element.getAsJsonObject();
                        players.add(new RemotePlayer(string(player, "name"), UUID.fromString(string(player, "uuid")),
                                string(player, "xuid"), string(player, "server"), from));
                    }
                }
                Node previous = nodes.get(from);
                nodes.put(from, new Node(from, previous == null ? "" : previous.address(), List.copyOf(players),
                        json.has("max") ? json.get("max").getAsInt() : 0, System.currentTimeMillis()));
            }
            case "login" -> {
                String name = string(json, "name");
                String xuid = string(json, "xuid");
                proxy.getPlayers().stream()
                        .filter(player -> player.getName().equalsIgnoreCase(name)
                                || (xuid != null && !xuid.isEmpty() && xuid.equals(player.getXuid())))
                        .filter(player -> !(player instanceof ProxiedPlayer proxied) || !proxied.isSwitching())
                        .forEach(player -> {
                            LOGGER.info("{} logged in on proxy {}; closing the session here", player.getName(), from);
                            player.disconnect(proxy.config().messages().get("logged-in-elsewhere"));
                        });
            }
            case "ban" -> {
                Firewall.Ban ban = gson.fromJson(json.get("ban"), Firewall.Ban.class);
                proxy.firewall().apply(ban);
                Moderation.disconnectCovered(proxy, ban);
            }
            case "unban" -> proxy.firewall().unbanQuietly(string(json, "target"));
            case "maintenance" -> proxy.maintenance().applyRemote(string(json, "target"), json.get("enabled").getAsBoolean());
            case "alert" -> proxy.broadcast(string(json, "message"));
            case "whitelist" -> proxy.accounts().applyWhitelist(string(json, "action"), string(json, "entry"));
            case "data" -> proxy.getSharedData().applyRemote(string(json, "key"), string(json, "value"));
            case "ticket" -> proxy.tickets().applyRemote(string(json, "key"),
                    gson.fromJson(json.get("ticket"), TransferTickets.Ticket.class));
            case "kick" -> proxy.getPlayer(string(json, "player"))
                    .ifPresent(player -> player.disconnect(string(json, "reason")));
            case "send" -> proxy.getPlayer(string(json, "player")).ifPresent(player ->
                    proxy.servers().get(string(json, "server")).ifPresent(player::connect));
            default -> {
                // A newer proxy may send more.
            }
        }
    }

    /** Sends this proxy's state; forgets peers that went silent. */
    private void tick() {
        JsonObject state = message("state");
        JsonArray players = new JsonArray();
        for (Player player : proxy.getPlayers()) {
            JsonObject json = new JsonObject();
            json.addProperty("name", player.getName());
            json.addProperty("uuid", player.getUniqueId().toString());
            json.addProperty("xuid", player.getXuid());
            json.addProperty("server", player.getCurrentServer().map(BackendServer::getName).orElse(null));
            players.add(json);
        }
        state.add("players", players);
        state.addProperty("max", proxy.config().listener().maxPlayers());
        broadcast(state);
        long now = System.currentTimeMillis();
        nodes.values().removeIf(node -> now - node.seenMillis() > NODE_TIMEOUT_MILLIS * 6);
    }

    private void broadcast(JsonObject message) {
        String line = gson.toJson(message);
        peers.values().forEach(peer -> peer.send(line));
    }

    // ------------------------------------------------------------------ connections

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = listener.accept();
                if (inboundCount.incrementAndGet() > MAX_INBOUND) {
                    // Each connection holds a thread until it proves the secret or times out: past the cap,
                    // anyone could hold the port with idle sockets.
                    inboundCount.decrementAndGet();
                    REFUSALS.warn(LOGGER, "Refused a cluster connection from {}: {} already open",
                            socket.getRemoteSocketAddress(), MAX_INBOUND);
                    socket.close();
                    continue;
                }
                Thread.ofVirtual().name("beacon-cluster-in").start(() -> {
                    try {
                        inbound(socket);
                    } finally {
                        inboundCount.decrementAndGet();
                    }
                });
            } catch (IOException e) {
                if (running) {
                    LOGGER.warn("Cluster listener error: {}", e.getMessage());
                }
            }
        }
    }

    /** A peer connecting to us: it proves it knows the secret, then sends its messages. */
    private void inbound(Socket socket) {
        String name = null;
        try (socket) {
            socket.setSoTimeout((int) NODE_TIMEOUT_MILLIS);
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            Writer writer = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);
            String nonce = org.pnx.beacon.forwarding.LinkAuth.newNonce();
            JsonObject challenge = message("challenge");
            challenge.addProperty("nonce", nonce);
            writeLine(writer, gson.toJson(challenge));
            JsonObject hello = read(reader);
            String claimed = hello == null ? null : string(hello, "name");
            if (claimed == null || !"hello".equals(string(hello, "type"))
                    || !MessageDigest.isEqual(answer(nonce, claimed).getBytes(StandardCharsets.UTF_8),
                    String.valueOf(string(hello, "answer")).getBytes(StandardCharsets.UTF_8))) {
                REFUSALS.warn(LOGGER, "Refused a cluster connection from {}: wrong secret", socket.getRemoteSocketAddress());
                JsonObject error = message("error");
                error.addProperty("message", "wrong cluster secret");
                writeLine(writer, gson.toJson(error));
                return;
            }
            if (claimed.equalsIgnoreCase(settings.name())) {
                JsonObject error = message("error");
                error.addProperty("message", "two proxies use the name " + claimed + "; give each one its own cluster.name");
                writeLine(writer, gson.toJson(error));
                return;
            }
            name = claimed;
            JsonObject welcome = message("welcome");
            welcome.addProperty("name", settings.name());
            writeLine(writer, gson.toJson(welcome));
            LOGGER.info("Proxy {} joined the cluster ({})", name, socket.getRemoteSocketAddress());
            nodes.put(name, new Node(name, String.valueOf(socket.getRemoteSocketAddress()), List.of(), 0,
                    System.currentTimeMillis()));
            JsonObject message;
            while (running && (message = read(reader)) != null) {
                try {
                    handle(name, message);
                } catch (RuntimeException e) {
                    LOGGER.warn("Bad cluster message from {}: {}", name, e.getMessage());
                }
            }
        } catch (IOException e) {
            LOGGER.debug("Cluster connection closed", e);
        } finally {
            if (name != null && running) {
                nodes.remove(name);
                LOGGER.warn("Proxy {} left the cluster", name);
            }
        }
    }

    /**
     * Our connection to one peer, reopened whenever it drops. Messages go through a queue written by the
     * peer's own thread: callers (player loops, logins, commands) never wait on a slow or stuck peer.
     */
    private final class Peer {
        private final String address;
        private final java.util.concurrent.BlockingQueue<String> outbox =
                new java.util.concurrent.LinkedBlockingQueue<>(OUTBOX_LIMIT);
        private volatile Socket socket;
        private volatile Writer writer;

        Peer(String address) {
            this.address = address;
        }

        boolean connected() {
            return writer != null;
        }

        void run() {
            long retry = 1;
            while (running) {
                int colon = address.lastIndexOf(':');
                Thread sender = null;
                try (Socket connection = new Socket()) {
                    connection.connect(new InetSocketAddress(address.substring(0, colon),
                            Integer.parseInt(address.substring(colon + 1))), 5_000);
                    connection.setKeepAlive(true);
                    // The handshake must answer in time; after it the peer stays silent, so no read timeout.
                    connection.setSoTimeout((int) NODE_TIMEOUT_MILLIS);
                    socket = connection;
                    BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
                    Writer out = new java.io.BufferedWriter(
                            new OutputStreamWriter(connection.getOutputStream(), StandardCharsets.UTF_8), 64 * 1024);
                    JsonObject challenge = read(reader);
                    if (challenge == null) {
                        throw new IOException("no challenge");
                    }
                    JsonObject hello = message("hello");
                    hello.addProperty("name", settings.name());
                    hello.addProperty("answer", answer(string(challenge, "nonce"), settings.name()));
                    writeLine(out, gson.toJson(hello));
                    JsonObject reply = read(reader);
                    if (reply == null || !"welcome".equals(string(reply, "type"))) {
                        LOGGER.error("Proxy at {} refused this proxy: {}", address,
                                reply == null ? "connection closed" : string(reply, "message"));
                        throw new IOException("refused");
                    }
                    connection.setSoTimeout(0);
                    outbox.clear(); // Nothing stale from a previous link.
                    writer = out;
                    sender = Thread.ofVirtual().name("beacon-cluster-out").start(() -> sendLoop(out));
                    retry = 1;
                    LOGGER.info("Connected to proxy {} at {}", string(reply, "name"), address);
                    // The peer never writes after the welcome: reading only notices when it goes away.
                    while (running && reader.read() != -1) {
                        // Nothing to do with it.
                    }
                } catch (IOException | RuntimeException e) {
                    if (running && retry == 1) {
                        LOGGER.warn("Cannot reach proxy at {} ({}); retrying in the background", address, e.getMessage());
                    }
                } finally {
                    writer = null;
                    socket = null;
                    if (sender != null) {
                        sender.interrupt();
                    }
                }
                try {
                    TimeUnit.SECONDS.sleep(retry);
                } catch (InterruptedException e) {
                    return;
                }
                retry = Math.min(30, retry * 2);
            }
        }

        /** Queues a message; dropped while the peer is not connected, as the state is resent every tick. */
        void send(String line) {
            if (writer == null) {
                return;
            }
            if (!outbox.offer(line)) {
                LOGGER.warn("Proxy at {} does not keep up ({} messages waiting); reconnecting to it", address, OUTBOX_LIMIT);
                close();
            }
        }

        private void sendLoop(Writer out) {
            try {
                java.util.List<String> burst = new java.util.ArrayList<>();
                while (!Thread.currentThread().isInterrupted()) {
                    burst.add(outbox.take());
                    // Whatever queued up meanwhile leaves with it, in one write to the socket: a flood of
                    // bans or tickets is one system call per burst instead of one per message.
                    outbox.drainTo(burst, MAX_BURST - 1);
                    writeLines(out, burst);
                    burst.clear();
                }
            } catch (InterruptedException e) {
                // The link closed.
            } catch (IOException e) {
                close();
            }
        }

        void close() {
            Socket current = socket;
            if (current != null) {
                try {
                    current.close();
                } catch (IOException ignored) {
                    // Closing anyway.
                }
            }
        }
    }

    private String answer(String nonce, String name) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(settings.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    mac.doFinal(("beacon-cluster|" + nonce + "|" + name).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonObject read(BufferedReader reader) throws IOException {
        String line = readLine(reader, MAX_LINE);
        if (line == null) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(line);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        } catch (JsonParseException e) {
            throw new IOException("malformed message");
        }
    }

    /**
     * One line, refused past {@code max} characters while it is read: an unauthenticated connection cannot
     * make the proxy buffer an endless line. Null at the end of the stream.
     */
    static String readLine(java.io.Reader reader, int max) throws IOException {
        StringBuilder line = new StringBuilder();
        int c;
        while ((c = reader.read()) != -1) {
            if (c == '\n') {
                int end = line.length();
                return end > 0 && line.charAt(end - 1) == '\r' ? line.substring(0, end - 1) : line.toString();
            }
            if (line.length() >= max) {
                throw new IOException("message too long");
            }
            line.append((char) c);
        }
        return line.isEmpty() ? null : line.toString();
    }

    /** Messages written to a peer in one go, at most. */
    static final int MAX_BURST = 256;

    static void writeLines(Writer writer, java.util.List<String> lines) throws IOException {
        for (String line : lines) {
            writer.write(line);
            writer.write('\n');
        }
        writer.flush();
    }

    private static void writeLine(Writer writer, String line) throws IOException {
        writer.write(line);
        writer.write('\n');
        writer.flush();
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
