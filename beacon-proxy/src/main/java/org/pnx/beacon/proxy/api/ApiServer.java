package org.pnx.beacon.proxy.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.GlobalEventExecutor;
import org.pnx.beacon.api.event.PostOrder;
import org.pnx.beacon.api.event.player.DisconnectEvent;
import org.pnx.beacon.api.event.player.LoginEvent;
import org.pnx.beacon.api.event.player.ServerConnectedEvent;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.pnx.beacon.proxy.server.Router;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST API and WebSocket event stream, for web panels, Discord bots and monitoring.
 * <p>
 * Every request needs the configured token ({@code Authorization: Bearer <token>}, or {@code ?token=} for
 * clients that cannot set headers, such as browsers opening a WebSocket). Events are pushed to every
 * client connected to {@code /api/events} as {@code {"type": ..., "time": ..., "data": {...}}}.
 */
public final class ApiServer {

    /** Refusals are caused by clients: limited, so a flood of connections cannot fill the log. */
    private static final org.pnx.beacon.proxy.util.LogLimiter REFUSALS = new org.pnx.beacon.proxy.util.LogLimiter(10);

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    private final BeaconProxy proxy;
    private final BeaconConfig.Api settings;
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private final ChannelGroup sockets = new DefaultChannelGroup("beacon-api-events", GlobalEventExecutor.INSTANCE);
    /** Open HTTP and WebSocket connections; past {@link #MAX_CONNECTIONS} new ones are refused. */
    private final java.util.concurrent.atomic.AtomicInteger open = new java.util.concurrent.atomic.AtomicInteger();
    static final int MAX_CONNECTIONS = 256;
    /** An HTTP connection that sends nothing for this long is closed (WebSocket clients are kept). */
    static final int IDLE_SECONDS = 60;
    private EventLoopGroup group;
    private Channel channel;

    /** Bytes an event stream client may fall behind before it is dropped. */
    static final long MAX_SOCKET_BACKLOG = 1024 * 1024;

    public ApiServer(BeaconProxy proxy, BeaconConfig.Api settings) {
        this.proxy = proxy;
        this.settings = settings;
    }

    public void start() {
        group = new MultiThreadIoEventLoopGroup(1, new DefaultThreadFactory("beacon-api", true), NioIoHandler.newFactory());
        channel = new ServerBootstrap()
                .group(group)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel channel) {
                        if (open.incrementAndGet() > MAX_CONNECTIONS) {
                            open.decrementAndGet();
                            REFUSALS.warn(LOGGER, "REST API: more than {} connections at once, refusing {}",
                                    MAX_CONNECTIONS, channel.remoteAddress());
                            channel.close();
                            return;
                        }
                        channel.closeFuture().addListener(closed -> open.decrementAndGet());
                        channel.pipeline()
                                .addLast(new io.netty.handler.timeout.IdleStateHandler(IDLE_SECONDS, 0, 0))
                                .addLast(new HttpServerCodec())
                                .addLast(new HttpObjectAggregator(64 * 1024))
                                .addLast(new ApiHandler(proxy, ApiServer.this));
                    }
                })
                .bind(new InetSocketAddress(settings.host(), settings.port()))
                .syncUninterruptibly()
                .channel();

        proxy.getEventManager().subscribe(null, LoginEvent.class, PostOrder.LAST, event -> {
            if (!event.isCancelled() && !event.isServerSwitch()) {
                publish("player_join", player(event.getPlayer()));
            }
        });
        proxy.getEventManager().subscribe(null, ServerConnectedEvent.class, PostOrder.LAST, event -> {
            Map<String, Object> data = player(event.player());
            data.put("server", event.server().getName());
            publish("player_server", data);
        });
        proxy.getEventManager().subscribe(null, DisconnectEvent.class, PostOrder.LAST, event -> {
            if (!event.serverSwitch()) {
                Map<String, Object> data = player(event.player());
                data.put("reason", event.reason());
                publish("player_leave", data);
            }
        });
        LOGGER.info("REST API listening on http://{}:{}/api", settings.host(), settings.port());
    }

    public void stop() {
        sockets.close().awaitUninterruptibly(2_000);
        if (channel != null) {
            channel.close().awaitUninterruptibly(2_000);
        }
        if (group != null) {
            group.shutdownGracefully(0, 1, java.util.concurrent.TimeUnit.SECONDS).awaitUninterruptibly(3_000);
        }
    }

    BeaconConfig.Api settings() {
        return settings;
    }

    Gson gson() {
        return gson;
    }

    void addSocket(Channel socket) {
        sockets.add(socket);
    }

    boolean isSocket(Channel channel) {
        return sockets.contains(channel);
    }

    /** Sends an event to every connected WebSocket client. */
    public void publish(String type, Map<String, ?> data) {
        if (sockets.isEmpty()) {
            return;
        }
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", type);
        event.put("time", System.currentTimeMillis());
        event.put("data", data);
        // Encoded once and shared by every client: each frame only takes a reference to the same bytes.
        io.netty.buffer.ByteBuf json = io.netty.buffer.Unpooled.copiedBuffer(gson.toJson(event),
                java.nio.charset.StandardCharsets.UTF_8);
        try {
            sendToSockets(json);
        } finally {
            json.release();
        }
    }

    private void sendToSockets(io.netty.buffer.ByteBuf json) {
        for (Channel socket : sockets) {
            // A dashboard that stopped reading would make every event queue up for it without limit.
            io.netty.channel.ChannelOutboundBuffer backlog = socket.unsafe().outboundBuffer();
            if (backlog != null && backlog.totalPendingWriteBytes() > MAX_SOCKET_BACKLOG) {
                LOGGER.warn("REST API: WebSocket client {} is not reading ({} KB waiting); closing it",
                        socket.remoteAddress(), backlog.totalPendingWriteBytes() / 1024);
                socket.close();
                continue;
            }
            socket.writeAndFlush(new TextWebSocketFrame(json.retainedDuplicate()));
        }
    }

    // ------------------------------------------------------------------ JSON views

    Map<String, Object> player(Player player) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("name", player.getName());
        json.put("uuid", player.getUniqueId().toString());
        json.put("xuid", player.getXuid());
        json.put("authenticated", player.isAuthenticated());
        json.put("server", player.getCurrentServer().map(BackendServer::getName).orElse(null));
        json.put("ping", player.getPing());
        json.put("address", player.getAddress().getAddress() == null ? player.getAddress().getHostString()
                : player.getAddress().getAddress().getHostAddress());
        json.put("protocol", player.getProtocolVersion());
        json.put("version", player.getMinecraftVersion());
        json.put("device", player.getDeviceOs());
        return json;
    }

    Map<String, Object> server(BackendServerImpl server) {
        BeaconConfig config = proxy.config();
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("name", server.getName());
        json.put("address", server.getInfo().address().getHostString() + ":" + server.getInfo().address().getPort());
        json.put("state", server.getStatus().state().name().toLowerCase());
        json.put("latency", server.getStatus().latencyMillis());
        json.put("players", server.getPlayers().size());
        json.put("reportedPlayers", server.getStatus().onlinePlayers());
        json.put("maxPlayers", server.getStatus().maxPlayers());
        json.put("full", Router.isFull(server));
        json.put("restricted", server.getInfo().restricted());
        json.put("maintenance", proxy.maintenance().isServer(server.getName()));
        json.put("linked", proxy.getMessenger().isLinked(server));
        json.put("queue", proxy.queue().sizes().getOrDefault(server.getName(), 0));
        json.put("health", server.getHealth().orElse(null));
        json.put("groups", config.groups().entrySet().stream()
                .filter(group -> group.getValue().stream().anyMatch(member -> member.equalsIgnoreCase(server.getName())))
                .map(Map.Entry::getKey).toList());
        return json;
    }

    Map<String, Object> status() {
        BeaconConfig config = proxy.config();
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("version", proxy.getVersion());
        json.put("uptimeSeconds", proxy.getUptime().toSeconds());
        json.put("players", proxy.getPlayerCount());
        json.put("maxPlayers", config.listener().maxPlayers());
        List<BackendServerImpl> servers = List.copyOf(proxy.servers().all());
        json.put("servers", servers.size());
        json.put("serversOnline", servers.stream().filter(server -> server.getStatus().isAvailable()).count());
        json.put("maintenance", Map.of("network", proxy.maintenance().isNetwork(), "servers", proxy.maintenance().servers()));
        json.put("minecraftVersion", proxy.codecs().latest().getMinecraftVersion());
        json.put("protocol", proxy.codecs().latest().getProtocolVersion());
        return json;
    }
}
