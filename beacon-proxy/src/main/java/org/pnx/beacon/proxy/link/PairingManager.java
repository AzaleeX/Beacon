package org.pnx.beacon.proxy.link;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.pnx.beacon.api.server.ServerInfo;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pairs a Beacon-PNX server that has no forwarding secret yet: the plugin connects to the link empty
 * handed ({@code pairing} request), Beacon answers {@code paired} with the forwarding secret, and the
 * plugin saves it in its own config and says hello properly from then on. The server is registered in
 * the server list at once and remembered in {@code paired-servers.json}, so it survives restarts and
 * config reloads without being written into config.yml by hand.
 * <p>
 * A request from a server on this machine is accepted automatically (see {@code pairing.auto-accept-local});
 * anything else waits for {@code pair accept <id>} on the console and expires after 30 seconds.
 */
public final class PairingManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final long PENDING_LIFETIME_MILLIS = 30_000;

    private final BeaconProxy proxy;
    private final Path file;
    private final Gson gson = new Gson();
    private final Map<String, PendingRequest> pending = new ConcurrentHashMap<>();
    private final Map<String, StoredServer> stored = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    private record StoredServer(String name, String address) {
    }

    /** A pairing request, waiting for a console decision or already being answered. */
    public record PendingRequest(String id, String name, int port, String software, String address,
                                 long createdAt, LinkServer.Session session) {

        public long ageSeconds() {
            return (System.currentTimeMillis() - createdAt) / 1000;
        }
    }

    public PairingManager(BeaconProxy proxy, Path file) {
        this.proxy = proxy;
        this.file = file;
    }

    /** Registers the servers paired earlier, keeping them around restarts and reloads. */
    public void load() {
        if (Files.notExists(file)) {
            return;
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(text);
            if (parsed.isJsonObject()) {
                JsonElement servers = parsed.getAsJsonObject().get("servers");
                if (servers instanceof JsonArray array) {
                    for (JsonElement element : array) {
                        JsonObject entry = element.isJsonObject() ? element.getAsJsonObject() : null;
                        if (entry == null) {
                            continue;
                        }
                        String name = text(entry, "name");
                        String address = text(entry, "address");
                        if (name != null && address != null) {
                            registerStored(name, address);
                        }
                    }
                }
            }
            if (!stored.isEmpty()) {
                LOGGER.info("{} paired server(s) loaded from {}", stored.size(), file.getFileName());
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Cannot read {}, servers paired on the link are ignored: {}", file, e.getMessage());
        }
    }

    private static String text(JsonObject json, String key) {
        JsonElement value = json.get(key);
        return value == null || !value.isJsonPrimitive() ? null : value.getAsString();
    }

    private void registerStored(String name, String address) {
        if (proxy.servers().get(name).isEmpty()) {
            InetSocketAddress parsed = address(name, address);
            if (parsed == null) {
                return;
            }
            try {
                proxy.servers().register(new ServerInfo(name, parsed, false));
                proxy.servers().markPaired(name);
            } catch (IllegalArgumentException e) {
                LOGGER.warn("Cannot re-register the paired server {}: {}", name, e.getMessage());
                return;
            }
        }
        stored.put(name.toLowerCase(Locale.ROOT), new StoredServer(name, address));
    }

    private InetSocketAddress address(String name, String address) {
        int colon = address.lastIndexOf(':');
        if (colon > 0) {
            try {
                return InetSocketAddress.createUnresolved(address.substring(0, colon),
                        Integer.parseInt(address.substring(colon + 1)));
            } catch (NumberFormatException ignored) {
                // Reported below.
            }
        }
        LOGGER.warn("{}: '{}' is not a host:port, paired server {} is ignored", file.getFileName(), address, name);
        return null;
    }

    /**
     * Handles a {@code pairing} request from a link session that has not authenticated yet; never
     * called once the session proved it knows the secret.
     */
    /** Pairing requests waiting for an operator, at most. */
    static final int MAX_PENDING = 16;
    /** Per address, so one machine cannot take every place in the queue. */
    static final int MAX_PENDING_PER_ADDRESS = 2;
    private static final org.pnx.beacon.proxy.util.LogLimiter REQUESTS = new org.pnx.beacon.proxy.util.LogLimiter(10);

    public void handle(LinkServer.Session session, String name, int port, String software) {
        InetSocketAddress origin = session.remoteAddress();
        if (origin == null || origin.getAddress() == null || port < 1 || port > 65535) {
            session.refuse("the pairing request carries no usable server port");
            return;
        }
        boolean local = origin.getAddress().isLoopbackAddress();
        String address = local ? "127.0.0.1" : origin.getAddress().getHostAddress();
        if (pointsAtProxy(origin.getAddress(), port, proxy.config())) {
            // Registering it would send players from Beacon to Beacon.
            LOGGER.warn("Refused to pair the server at {}:{}: Beacon itself listens on port {}. Give the server "
                    + "another port (server port in pnx.yml) and restart it", address, port, port);
            session.refuse("this server uses port " + port + ", which Beacon listens on; give it another port "
                    + "and restart it");
            return;
        }
        if (local && proxy.config().pairing().autoAcceptLocal()) {
            quietAccept(newRequest("local", name, port, software, address, session));
            return;
        }
        // Anyone who reaches the link port may ask, without a secret: one request per connection, a few in all,
        // so a script cannot fill the console (and the memory) with requests.
        if (pending.values().stream().anyMatch(other -> other.session() == session)) {
            session.refuse("a pairing request of this connection already waits for an answer");
            return;
        }
        String source = UnverifiedSlots.group(origin.getAddress());
        if (pending.values().stream().filter(other -> source.equals(sourceOf(other))).count()
                >= MAX_PENDING_PER_ADDRESS) {
            REQUESTS.warn(LOGGER, "Refused a pairing request from {}:{}: {} requests from that address already "
                    + "wait for an answer", address, port, MAX_PENDING_PER_ADDRESS);
            session.refuse("this address already has pairing requests waiting for an answer; try again later");
            return;
        }
        if (pending.size() >= MAX_PENDING) {
            REQUESTS.warn(LOGGER, "Refused a pairing request from {}:{}: {} requests already wait for an answer",
                    address, port, MAX_PENDING);
            session.refuse("too many pairing requests wait for an answer; try again later");
            return;
        }
        String id = newId();
        PendingRequest request = newRequest(id, name, port, software, address, session);
        pending.put(id, request);
        REQUESTS.info(LOGGER, "Pairing request from {}:{} ({}): decide with 'pair accept {}' or 'pair deny {}' on the "
                + "console; it expires in {} seconds", address, port,
                software == null ? "unknown software" : software, id, id, PENDING_LIFETIME_MILLIS / 1000);
        JsonObject out = new JsonObject();
        out.addProperty("type", "pair_pending");
        out.addProperty("id", id);
        session.send(out);
    }

    /** The source a request came from, as {@link UnverifiedSlots#group} counts it (IPv6 by /64). */
    private static String sourceOf(PendingRequest request) {
        InetSocketAddress origin = request.session() == null ? null : request.session().remoteAddress();
        return origin == null ? request.address() : UnverifiedSlots.group(origin.getAddress());
    }

    /** Whether {@code session} has a request waiting for an operator. */
    public boolean isWaiting(LinkServer.Session session) {
        return pending.values().stream().anyMatch(request -> request.session() == session);
    }

    private PendingRequest newRequest(String id, String name, int port, String software, String address,
                                      LinkServer.Session session) {
        return new PendingRequest(id, name, port, software, address, System.currentTimeMillis(), session);
    }

    private String newId() {
        return String.format("%04x%04x", random.nextInt(0x10000), random.nextInt(0x10000));
    }

    /** The session is gone: its requests can no longer be answered. */
    public void drop(LinkServer.Session session) {
        pending.values().removeIf(request -> request.session() == session);
    }

    /** Drops expired requests; called from a background task. */
    public void cleanup() {
        pending.values().removeIf(request -> request.createdAt() + PENDING_LIFETIME_MILLIS < System.currentTimeMillis());
    }

    /** Requests waiting for a console decision. */
    public Collection<PendingRequest> pendingRequests() {
        List<PendingRequest> list = new ArrayList<>(pending.values());
        list.sort((a, b) -> Long.compare(a.createdAt(), b.createdAt()));
        return list;
    }

    /** {@code pair accept <id>}. False when there is no such request. */
    public boolean accept(String id) {
        PendingRequest request = pending.remove(id);
        if (request == null || request.createdAt() + PENDING_LIFETIME_MILLIS < System.currentTimeMillis()) {
            return false;
        }
        quietAccept(request);
        return true;
    }

    /** {@code pair deny <id>}. False when there is no such request. */
    public boolean deny(String id) {
        PendingRequest request = pending.remove(id);
        if (request == null) {
            return false;
        }
        LOGGER.info("Pairing request id {} from {}:{} denied", id, request.address(), request.port());
        if (request.session() != null) {
            JsonObject out = new JsonObject();
            out.addProperty("type", "pair_denied");
            request.session().send(out);
        }
        proxy.publish("pairing_denied", Map.of("id", id, "address", request.address(),
                "port", request.port()));
        return true;
    }

    private void quietAccept(PendingRequest request) {
        try {
            acceptRequest(request);
        } catch (RuntimeException e) {
            LOGGER.error("Pairing of {}:{} failed", request.address(), request.port(), e);
        }
    }

    /** One accepted request: register (remember) the server and hand the secret to its plugin. */
    private void acceptRequest(PendingRequest request) {
        String secret = proxy.config().forwarding().secret();
        if (secret == null || secret.length() < 16) {
            LOGGER.error("Cannot pair the server at {}:{}: forwarding.secret is not usable, set it in "
                    + "config.yml first", request.address(), request.port());
            return;
        }
        if (request.session() != null && !request.session().isActive()) {
            return; // The plugin already left; it will pair again.
        }
        String name = registerServer(request);
        JsonObject paired = new JsonObject();
        paired.addProperty("type", "paired");
        paired.addProperty("secret", secret);
        paired.addProperty("server", name);
        if (request.session() != null) {
            request.session().send(paired);
        }
        LOGGER.info("Server {} ({}:{}) is paired{}", name, request.address(), request.port(),
                request.software() == null ? "" : ", running " + request.software());
        proxy.publish("server_paired", Map.of("server", name, "address",
                request.address() + ":" + request.port()));
        saver.request();
    }

    /**
     * Registers the paired server in the registry under a free name: the plugin's chosen one, or
     * {@code server-<port>}; a name already given another server gets a suffix. Returns the plain
     * name when the same host:port pairs again.
     */
    private String registerServer(PendingRequest request) {
        Optional<BackendServerImpl> same = proxy.servers().all().stream()
                .filter(server -> request.port() == server.getInfo().address().getPort()
                        && request.address().equals(server.getInfo().address().getHostString()))
                .findFirst();
        if (same.isPresent()) {
            String name = same.get().getName();
            stored.put(name.toLowerCase(Locale.ROOT),
                    new StoredServer(name, request.address() + ":" + request.port()));
            return name;
        }
        String base = request.name() == null || request.name().isBlank()
                || request.name().contains(" ") ? "server-" + request.port() : request.name().replace(' ', '_');
        String name = base;
        int suffix = 2;
        while (proxy.servers().get(name).isPresent()) {
            name = base + "-" + suffix++;
        }
        proxy.servers().register(new ServerInfo(name,
                InetSocketAddress.createUnresolved(request.address(), request.port()), false));
        proxy.servers().markPaired(name);
        stored.put(name.toLowerCase(Locale.ROOT), new StoredServer(name, request.address() + ":" + request.port()));
        return name;
    }

    /**
     * A paired server said hello from another port than the one it was paired with (its port changed, for
     * example after a clash with Beacon's own): its address follows, so players reach it where it is now.
     */
    public void relocate(LinkServer.Session session, BackendServerImpl server, int port) {
        InetSocketAddress origin = session.remoteAddress();
        if (!proxy.servers().isPaired(server.getName()) || origin == null || origin.getAddress() == null
                || port < 1 || port > 65535 || server.getInfo().address().getPort() == port) {
            return;
        }
        if (pointsAtProxy(origin.getAddress(), port, proxy.config())) {
            LOGGER.warn("Server {} now says it listens on port {}, which is Beacon's own port: give it another port",
                    server.getName(), port);
            return;
        }
        String host = origin.getAddress().isLoopbackAddress() ? "127.0.0.1" : origin.getAddress().getHostAddress();
        ServerInfo previous = server.getInfo();
        proxy.servers().move(server, new ServerInfo(previous.name(), InetSocketAddress.createUnresolved(host, port),
                previous.restricted(), previous.transport()));
        stored.put(server.getName().toLowerCase(Locale.ROOT), new StoredServer(server.getName(), host + ":" + port));
        saver.request();
        LOGGER.info("Paired server {} moved from {} to {}:{}", server.getName(), previous.address(), host, port);
    }

    /**
     * Whether {@code address:port} is this proxy: a local address (loopback, wildcard or one of this
     * machine's interfaces) on Beacon's listener or NetherNet port.
     */
    static boolean pointsAtProxy(InetAddress address, int port, BeaconConfig config) {
        boolean proxyPort = port == config.listener().port()
                || (config.netherNet().enabled() && port == config.netherNet().port());
        if (!proxyPort || address == null) {
            return false;
        }
        if (address.isLoopbackAddress() || address.isAnyLocalAddress()) {
            return true;
        }
        try {
            return java.net.NetworkInterface.getByInetAddress(address) != null;
        } catch (java.net.SocketException e) {
            return false;
        }
    }

    /** Saves off the link's network thread, where pairing requests and port changes arrive. */
    private final org.pnx.beacon.proxy.util.BackgroundSaver saver =
            new org.pnx.beacon.proxy.util.BackgroundSaver("beacon-pairing-save", this::persist);

    /** Writes what is still pending; called when the proxy stops. */
    public void close() {
        saver.close();
    }

    private synchronized void persist() {
        try {
            JsonObject root = new JsonObject();
            JsonArray array = new JsonArray();
            for (StoredServer server : stored.values()) {
                JsonObject entry = new JsonObject();
                entry.addProperty("name", server.name());
                entry.addProperty("address", server.address());
                array.add(entry);
            }
            root.add("servers", array);
            org.pnx.beacon.proxy.util.AtomicFiles.writeString(file, gson.toJson(root));
        } catch (IOException e) {
            LOGGER.error("Cannot save paired-servers.json: {}", e.getMessage());
        }
    }
}
