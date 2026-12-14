package org.pnx.beacon.proxy.link;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.LineBasedFrameDecoder;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.handler.codec.string.StringDecoder;
import io.netty.handler.codec.string.StringEncoder;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.concurrent.DefaultThreadFactory;
import org.pnx.beacon.api.event.server.ServerMessageEvent;
import org.pnx.beacon.api.messaging.Messenger;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.api.server.ServerHealth;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.forwarding.LinkAuth;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.ArrayList;
import java.util.TreeMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * The Beacon link: a TCP channel from each server's Beacon-PNX plugin to the proxy.
 * <p>
 * Over it the server reports its health (TPS, memory, players) every few seconds, plugins on both sides
 * exchange messages, the shared {@link SharedDataStore} stays in sync, and the proxy runs console commands
 * on servers. One JSON object per line; the server proves it knows the forwarding secret by answering a
 * challenge ({@link LinkAuth}) before anything else is accepted.
 * <p>
 * A link that closes is also the fastest crash detector: a killed server process closes its socket at
 * once, long before RakNet notices, so its players can be moved right away.
 */
public final class LinkServer implements Messenger {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final int MAX_LINE = 1024 * 1024;
    /** Wrong-secret refusals come from whoever reaches the port: limited, so a flood cannot fill the log. */
    private static final org.pnx.beacon.proxy.util.LogLimiter REFUSALS = new org.pnx.beacon.proxy.util.LogLimiter(10);
    /** A server reports every 2 s; silence for this long means the link is dead. */
    private static final int IDLE_SECONDS = 15;
    /**
     * How often the proxy says it is alive to a linked server. Beacon-PNX gives up on a link that stays
     * silent for four beats: without it, a proxy host that vanished without closing the connection (power
     * cut, network split) kept the server waiting on a dead socket for minutes, until TCP gave up.
     */
    static final int HEARTBEAT_SECONDS = 5;
    /**
     * Time a connection has to prove the secret or file a pairing request. Without it, one that keeps sending
     * something would hold its unverified slot for ever, the idle timeout never firing.
     */
    static final int HANDSHAKE_SECONDS = 10;
    /** Bytes waiting to be sent to one server before its link is considered stuck. */
    static final long MAX_BACKLOG = 16L * 1024 * 1024;
    /**
     * Connections that have not proved the secret yet (pairing ones included), in all and per address: the
     * port takes connections before any secret, so without a cap anyone could hold thousands open. Linked
     * servers do not count, so a flood of idle connections cannot keep the real servers out, and one
     * address cannot use up the room of the others.
     */
    static final int MAX_UNVERIFIED = 256;
    static final int MAX_UNVERIFIED_PER_ADDRESS = 4;
    private final UnverifiedSlots unverified = new UnverifiedSlots(MAX_UNVERIFIED, MAX_UNVERIFIED_PER_ADDRESS);

    private final BeaconProxy proxy;
    private final SharedDataStore data;
    private final PairingManager pairing;
    private final Gson gson = new Gson();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private EventLoopGroup group;
    private Channel channel;

    public LinkServer(BeaconProxy proxy, SharedDataStore data, PairingManager pairing) {
        this.proxy = proxy;
        this.data = data;
        this.pairing = pairing;
        data.onChange((key, value) -> {
            JsonObject update = message("data_update");
            update.addProperty("key", key);
            update.addProperty("value", value);
            sendToAll(update, null);
        });
    }

    public void start(BeaconConfig.Link settings) {
        group = new MultiThreadIoEventLoopGroup(1, new DefaultThreadFactory("beacon-link", true), NioIoHandler.newFactory());
        if (proxy.watchdog() != null) {
            proxy.watchdog().watch(group);
        }
        channel = new ServerBootstrap()
                .group(group)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel channel) {
                        java.net.InetAddress address = channel.remoteAddress() == null ? null
                                : channel.remoteAddress().getAddress();
                        if (!unverified.tryAcquire(address)) {
                            REFUSALS.warn(LOGGER, "Beacon link: too many connections waiting to prove the secret "
                                    + "(at most {} from one address, {} in all), refusing {}",
                                    MAX_UNVERIFIED_PER_ADDRESS, MAX_UNVERIFIED, channel.remoteAddress());
                            channel.close();
                            return;
                        }
                        Session session = new Session(address);
                        channel.closeFuture().addListener(closed -> session.releaseSlot());
                        channel.pipeline()
                                .addLast(new IdleStateHandler(IDLE_SECONDS, 0, 0))
                                .addLast(new LineBasedFrameDecoder(MAX_LINE))
                                .addLast(new StringDecoder(StandardCharsets.UTF_8))
                                .addLast(new StringEncoder(StandardCharsets.UTF_8))
                                .addLast(session);
                    }
                })
                .bind(new InetSocketAddress(settings.host(), settings.port()))
                .syncUninterruptibly()
                .channel();
        LOGGER.info("Beacon link listening on {}:{} for Beacon-PNX servers", settings.host(), settings.port());
    }

    public void stop() {
        sessions.values().forEach(session -> session.ctx.close());
        if (channel != null) {
            channel.close().awaitUninterruptibly(2_000);
        }
        if (group != null) {
            group.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitUninterruptibly(3_000);
        }
    }

    // ------------------------------------------------------------------ Messenger

    @Override
    public boolean isLinked(BackendServer server) {
        return sessions.containsKey(key(server.getName()));
    }

    @Override
    public boolean send(BackendServer server, String channel, String payload) {
        return send(server.getName(), channel, payload, "proxy");
    }

    private boolean send(String server, String channel, String payload, String from) {
        Session session = sessions.get(key(server));
        if (session == null) {
            return false;
        }
        session.send(messageFor(channel, payload, from));
        return true;
    }

    @Override
    public int broadcast(String channel, String payload) {
        sendToAll(messageFor(channel, payload, "proxy"), null);
        return sessions.size();
    }

    @Override
    public boolean dispatchCommand(BackendServer server, String command) {
        Session session = sessions.get(key(server.getName()));
        if (session == null) {
            return false;
        }
        JsonObject message = message("command");
        message.addProperty("command", command);
        session.send(message);
        return true;
    }

    /** Names of the servers currently linked. */
    public List<String> linkedServers() {
        return sessions.values().stream().map(session -> session.server.getName()).sorted().toList();
    }

    /** Pairing requests of plugins without a secret, for the {@code pair} command. */
    public PairingManager pairing() {
        return pairing;
    }

    /**
     * Sends {@code message} to every linked server but {@code except}: written as JSON once, not once per
     * server (shared data changes and broadcasts reach every server).
     */
    private void sendToAll(JsonObject message, Session except) {
        if (sessions.isEmpty()) {
            return;
        }
        String line = gson.toJson(message) + "\n";
        for (Session session : sessions.values()) {
            if (session != except) {
                session.sendLine(line);
            }
        }
    }

    private static JsonObject message(String type) {
        JsonObject message = new JsonObject();
        message.addProperty("type", type);
        return message;
    }

    private static JsonObject messageFor(String channel, String payload, String from) {
        JsonObject message = message("message");
        message.addProperty("channel", channel);
        message.addProperty("payload", payload);
        message.addProperty("from", from);
        return message;
    }

    private static String key(String server) {
        return server.toLowerCase(Locale.ROOT);
    }

    private static String string(JsonObject json, String key) {
        JsonElement value = json.get(key);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive() ? null : value.getAsString();
    }

    // ------------------------------------------------------------------ one connection

    final class Session extends SimpleChannelInboundHandler<String> {

        private final String nonce = LinkAuth.newNonce();
        private final java.net.InetAddress address;
        private final java.util.concurrent.atomic.AtomicBoolean slotHeld = new java.util.concurrent.atomic.AtomicBoolean(true);
        private ChannelHandlerContext ctx;
        private BackendServerImpl server;

        Session(java.net.InetAddress address) {
            this.address = address;
        }

        /** Gives back the unverified slot, once: when the secret is proved, or when the connection closes. */
        void releaseSlot() {
            if (slotHeld.compareAndSet(true, false)) {
                unverified.release(address);
            }
        }

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            this.ctx = ctx;
            JsonObject challenge = message("challenge");
            challenge.addProperty("nonce", nonce);
            challenge.addProperty("version", LinkAuth.VERSION);
            send(challenge);
            ctx.executor().schedule(() -> {
                if (server == null && !pairing.isWaiting(this) && ctx.channel().isActive()) {
                    REFUSALS.warn(LOGGER, "Beacon link: {} did not prove the secret within {} s; closing it",
                            ctx.channel().remoteAddress(), HANDSHAKE_SECONDS);
                    ctx.close();
                }
            }, HANDSHAKE_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
            // A pairing request keeps the connection past the first deadline, but never past its own
            // lifetime: expired, denied or not, a connection still without the secret then goes.
            ctx.executor().schedule(() -> {
                if (server == null && ctx.channel().isActive()) {
                    REFUSALS.warn(LOGGER, "Beacon link: {} still has not proved the secret; closing it",
                            ctx.channel().remoteAddress());
                    ctx.close();
                }
            }, PairingManager.PENDING_LIFETIME_MILLIS + HANDSHAKE_SECONDS * 1000L,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        void send(JsonObject message) {
            sendLine(gson.toJson(message) + "\n");
        }

        void sendLine(String line) {
            if (ctx == null || !ctx.channel().isActive()) {
                return;
            }
            // A server that stopped reading its link (frozen main thread, full socket) would make the
            // proxy queue every message for it without limit: past MAX_BACKLOG the link is closed, and
            // Beacon-PNX reconnects once its server reads again.
            io.netty.channel.ChannelOutboundBuffer backlog = ctx.channel().unsafe().outboundBuffer();
            if (backlog != null && backlog.totalPendingWriteBytes() > MAX_BACKLOG) {
                LOGGER.warn("Beacon link of {} is not reading ({} KB waiting); closing it",
                        server == null ? ctx.channel().remoteAddress() : server.getName(),
                        backlog.totalPendingWriteBytes() / 1024);
                ctx.close();
                return;
            }
            ctx.writeAndFlush(line);
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, String line) {
            JsonObject json;
            try {
                JsonElement parsed = JsonParser.parseString(line);
                if (!parsed.isJsonObject()) {
                    if (server == null) {
                        refuse("say hello first"); // nothing but a hello or a pairing request before the secret
                    }
                    return;
                }
                json = parsed.getAsJsonObject();
            } catch (JsonParseException e) {
                refuse("malformed message");
                return;
            }
            String type = string(json, "type");
            if (server == null) {
                if ("hello".equals(type)) {
                    authenticate(json);
                } else if ("pairing".equals(type)) {
                    pairing.handle(this, string(json, "name"), (int) number(json, "port"),
                            string(json, "software"));
                } else if ("health".equals(type)) {
                    // Beacon-PNX reports its health from the moment it connects: a report that overtakes the
                    // hello (the proxy was slow to send its challenge) or arrives while a pairing request
                    // waits for its operator is ignored. It used to refuse the link, which then came back
                    // a few seconds later. The handshake deadline still applies.
                } else {
                    refuse("say hello first");
                }
                return;
            }
            switch (type == null ? "" : type) {
                case "health" -> server.setHealth(new ServerHealth(
                        number(json, "tps"), number(json, "tickUsage"), (long) number(json, "memoryUsed"),
                        (long) number(json, "memoryMax"), (int) number(json, "players"), (int) number(json, "maxPlayers"),
                        System.currentTimeMillis()));
                case "message" -> relay(json);
                case "data_set" -> {
                    String key = string(json, "key");
                    try {
                        data.set(key, string(json, "value"));
                    } catch (IllegalArgumentException e) {
                        LOGGER.warn("{} sent invalid shared data: {}", server.getName(), e.getMessage());
                    }
                }
                default -> {
                    // Newer plugins may send types this proxy does not know yet.
                }
            }
        }

        private void authenticate(JsonObject hello) {
            String name = string(hello, "server");
            int port = (int) number(hello, "port");
            Optional<BackendServerImpl> match = name != null && !name.isBlank()
                    ? proxy.servers().get(name)
                    : byPort(port);
            if (match.isEmpty()) {
                refuse(name != null && !name.isBlank()
                        ? "no server named '" + name + "' in Beacon's config.yml"
                        : "cannot tell which server listens on port " + port + "; set link.server-name in Beacon-PNX's config.yml");
                return;
            }
            String claimed = name == null ? "" : name;
            if (!LinkAuth.verify(proxy.config().forwarding().secretBytes(), nonce, claimed, port, string(hello, "answer"))) {
                REFUSALS.warn(LOGGER, "Refused a Beacon link from {}: wrong secret", ctx.channel().remoteAddress());
                refuse("wrong secret: use the same secret as forwarding.secret in Beacon's config.yml");
                return;
            }
            server = match.get();
            releaseSlot(); // proved the secret: no longer counts against the unverified caps
            pairing.relocate(this, server, port);
            server.setSoftware(string(hello, "software"));
            Session previous = sessions.put(key(server.getName()), this);
            if (previous != null && previous != this) {
                previous.server = null;
                previous.ctx.close();
            }
            JsonObject welcome = message("welcome");
            welcome.addProperty("server", server.getName());
            welcome.addProperty("proxy", "Beacon " + proxy.getVersion());
            welcome.add("data", gson.toJsonTree(data.entries("")));
            welcome.addProperty("heartbeat", HEARTBEAT_SECONDS);
            send(welcome);
            io.netty.util.concurrent.ScheduledFuture<?> beat = ctx.executor().scheduleAtFixedRate(() -> {
                if (server != null) {
                    send(message("ping"));
                }
            }, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
            ctx.channel().closeFuture().addListener(closed -> beat.cancel(false));
            LOGGER.info("Server {} is linked ({}){}", server.getName(), ctx.channel().remoteAddress(),
                    server.software() == null ? "" : ", running " + server.software());
            warnAboutMixedBuilds();
            proxy.publish("server_link", Map.of("server", server.getName(), "linked", true));
            proxy.checkServerSoon(server);
        }

        private Optional<BackendServerImpl> byPort(int port) {
            List<BackendServerImpl> candidates = proxy.servers().all().stream()
                    .filter(server -> server.getInfo().address().getPort() == port)
                    .toList();
            return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
        }

        /** A message from a server plugin: to the proxy, to another server, or to every server. */
        private void relay(JsonObject json) {
            String channel = string(json, "channel");
            String payload = string(json, "payload");
            if (channel == null || payload == null) {
                return;
            }
            String target = string(json, "target");
            if (target == null || target.isEmpty() || target.equals("proxy")) {
                proxy.getEventManager().fire(new ServerMessageEvent(server, channel, payload));
            } else if (target.equals("*")) {
                proxy.getEventManager().fire(new ServerMessageEvent(server, channel, payload));
                sendToAll(messageFor(channel, payload, server.getName()), this);
            } else {
                LinkServer.this.send(target, channel, payload, server.getName());
            }
        }

        void refuse(String reason) {
            JsonObject error = message("error");
            error.addProperty("message", reason);
            send(error);
            ctx.close();
        }

        /** The address of the connecting server. */
        InetSocketAddress remoteAddress() {
            return ctx == null ? null : (InetSocketAddress) ctx.channel().remoteAddress();
        }

        boolean isActive() {
            return ctx != null && ctx.channel().isActive();
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object event) {
            if (event instanceof IdleStateEvent) {
                LOGGER.warn("Beacon link of {} went silent; closing it",
                        server == null ? ctx.channel().remoteAddress() : server.getName());
                ctx.close();
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            pairing.drop(this);
            BackendServerImpl lost = server;
            if (lost == null || !sessions.remove(key(lost.getName()), this)) {
                return;
            }
            lost.setHealth(null);
            LOGGER.warn("Server {} is no longer linked", lost.getName());
            proxy.publish("server_link", Map.of("server", lost.getName(), "linked", false));
            checkCrash(lost);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            if (cause instanceof TooLongFrameException) {
                refuse("message too long");
            } else {
                LOGGER.debug("Beacon link error", cause);
                ctx.close();
            }
        }
    }

    /**
     * Warns when linked servers run different builds: a fast switch between them cannot keep the client's world
     * consistent, so Beacon reconnects players between them instead.
     */
    private void warnAboutMixedBuilds() {
        if (proxy.config().transfer().mode() != BeaconConfig.TransferMode.FAST) {
            return;
        }
        Map<String, List<String>> builds = new TreeMap<>();
        for (BackendServerImpl server : proxy.servers().all()) {
            if (server.software() != null) {
                builds.computeIfAbsent(server.software(), ignored -> new ArrayList<>()).add(server.getName());
            }
        }
        if (builds.size() > 1) {
            LOGGER.warn("Linked servers run different builds, so players switching between them reconnect instead of "
                    + "fast switching. Run the same PowerNukkitX jar everywhere to fast switch: {}", builds);
        }
    }

    /**
     * The link of {@code server} closed. When the server does not answer pings either, it crashed: its
     * players are moved at once instead of waiting for their connections to time out. Two pings must fail,
     * so one lost datagram after a link hiccup does not move everyone off a server that is fine.
     */
    private void checkCrash(BackendServerImpl server) {
        BeaconConfig.HealthCheck settings = proxy.config().healthCheck();
        if (!settings.evacuateOnCrash() || server.getPlayers().isEmpty()) {
            return;
        }
        Duration timeout = Duration.ofMillis(settings.timeoutMillis());
        proxy.pinger().ping(server.getInfo(), timeout)
                .thenCompose(first -> first.state() == ServerStatus.State.OFFLINE
                        ? proxy.pinger().ping(server.getInfo(), timeout) : java.util.concurrent.CompletableFuture.completedFuture(first))
                .thenAccept(status -> {
                    server.setStatus(status);
                    if (status.state() == ServerStatus.State.OFFLINE && !isLinked(server)) {
                        LOGGER.warn("Server {} crashed: moving its {} player(s)", server.getName(), server.getPlayers().size());
                        proxy.evacuate(server, "Server " + server.getName() + " stopped responding");
                    }
                });
    }

    private static double number(JsonObject json, String key) {
        JsonElement value = json.get(key);
        try {
            return value == null || !value.isJsonPrimitive() ? 0 : value.getAsDouble();
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
