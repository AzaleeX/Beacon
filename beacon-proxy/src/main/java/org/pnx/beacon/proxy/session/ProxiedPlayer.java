package org.pnx.beacon.proxy.session;

import io.netty.buffer.ByteBuf;
import io.netty.channel.EventLoop;
import io.netty.util.ReferenceCountUtil;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.TextPacketType;
import org.cloudburstmc.protocol.bedrock.data.payload.text.MessageAndParams;
import org.cloudburstmc.protocol.bedrock.data.payload.text.MessageOnly;
import org.cloudburstmc.protocol.bedrock.data.payload.text.TextPacketBody;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.common.util.VarInts;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.data.PlayStatus;
import org.cloudburstmc.protocol.bedrock.data.PlayerActionType;
import org.cloudburstmc.protocol.bedrock.data.PlayerRespawnState;
import org.cloudburstmc.protocol.bedrock.data.payload.chunk.HeightMapDataType;
import org.cloudburstmc.protocol.bedrock.data.payload.chunk.SubChunkHeightmapData;
import org.cloudburstmc.protocol.bedrock.data.payload.chunk.SubChunkPacketData;
import org.cloudburstmc.protocol.bedrock.data.payload.chunk.SubChunkRequestResult;
import org.cloudburstmc.protocol.bedrock.data.ResourcePackResponse;
import org.cloudburstmc.protocol.bedrock.data.ServerboundLoadingScreenPacketType;
import org.cloudburstmc.protocol.bedrock.data.payload.common.DimensionType;
import org.cloudburstmc.protocol.bedrock.data.payload.move.PositionMode;
import org.cloudburstmc.protocol.bedrock.packet.AvailableCommandsPacket;
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket;
import org.cloudburstmc.protocol.bedrock.packet.GameRulesChangedPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkChunkPublisherUpdatePacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayStatusPacket;
import org.cloudburstmc.protocol.bedrock.packet.ServerboundLoadingScreenPacket;
import org.cloudburstmc.protocol.bedrock.packet.SubChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.SubChunkRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerActionPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket;
import org.cloudburstmc.protocol.bedrock.packet.RespawnPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackClientResponsePacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackStackPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePacksInfoPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetDifficultyPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetPlayerGameTypePacket;
import org.cloudburstmc.protocol.bedrock.packet.SetTimePacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.cloudburstmc.protocol.bedrock.packet.StopSoundPacket;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.protocol.bedrock.data.GameType;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.CommandRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetLocalPlayerAsInitializedPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.cloudburstmc.protocol.bedrock.packet.TransferPacket;
import org.pnx.beacon.api.command.Command;
import org.pnx.beacon.api.event.player.ChooseInitialServerEvent;
import org.pnx.beacon.api.event.player.DisconnectEvent;
import org.pnx.beacon.api.event.player.KickedFromServerEvent;
import org.pnx.beacon.api.event.player.ServerConnectedEvent;
import org.pnx.beacon.api.event.player.ServerPreConnectEvent;
import org.pnx.beacon.api.player.ConnectResult;
import org.pnx.beacon.api.player.Player;
import org.cloudburstmc.netty.util.nethernet.OperatorIdentity;
import org.jose4j.lang.JoseException;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.api.server.ServerTransport;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.auth.Identity;
import org.pnx.beacon.proxy.command.CommandTree;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.network.BedrockConnection;
import org.pnx.beacon.proxy.network.PacketHandler;
import org.pnx.beacon.proxy.network.ProtocolCodecs;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.pnx.beacon.proxy.server.Router;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.KeyPair;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * A player on the proxy, and the relay between their client and the backend server they play on.
 * <p>
 * All mutable state is confined to the client connection's event loop; public API methods hop onto it.
 * <p>
 * Switching servers reconnects the client through the proxy: Beacon issues a {@link TransferTickets
 * ticket}, sends the client a transfer to the proxy's own address, and routes the next login straight to
 * the target. The client goes through a normal loading screen and receives a world from a single server,
 * so there is no entity-id rewriting and no state that can go out of sync between two servers.
 */
public final class ProxiedPlayer implements Player, PacketHandler, BackendConnection.Listener {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProxiedPlayer.class);
    /** Packets the client may send before a backend accepted it; a real client sends a handful at most. */
    private static final int MAX_PENDING_PACKETS = 512;
    private static final long SWITCH_TIMEOUT_SECONDS = 15;

    private final BeaconProxy proxy;
    private final BedrockConnection client;
    private final ProtocolCodecs.Codecs codecs;
    private final Identity identity;
    private final InetSocketAddress address;
    private final EventLoop loop;

    private final ArrayDeque<BedrockPacketWrapper> pendingToBackend = new ArrayDeque<>();
    private BackendConnection backend;
    private volatile BackendServerImpl currentServer;
    private volatile boolean connected = true;
    private volatile boolean joined;
    private boolean switching;
    private boolean spawned;
    private String pendingNotice;
    /** Waiting for a two-factor code: commands and chat stay on the proxy. */
    private volatile boolean locked;
    /** What the servers showed, for fast switching; null when fast switching is off. */
    private final WorldTracker tracker;
    private final Set<Integer> trackedPackets;
    private final Set<Integer> swappablePackets;
    /** Entity id translation after a fast switch; null while the ids match. */
    private EntityIdSwap swap;
    private FastTransfer fastTransfer;
    private int chunkRadius = 8;
    /** The current server sends its chunks in sub-chunk request mode, as read from its last chunk. */
    private boolean subChunkRequests;

    ProxiedPlayer(BeaconProxy proxy, BedrockConnection client, ProtocolCodecs.Codecs codecs, Identity identity) {
        this.proxy = proxy;
        this.client = client;
        this.codecs = codecs;
        this.identity = identity;
        this.address = client.remoteAddress();
        this.loop = client.channel().eventLoop();
        boolean fast = proxy.config().transfer().mode() == BeaconConfig.TransferMode.FAST;
        this.tracker = fast ? new WorldTracker() : null;
        this.trackedPackets = fast ? packetIds(WorldTracker.TRACKED) : Set.of();
        this.swappablePackets = fast ? EntityIdSwap.affectedPackets(codecs.full()) : Set.of();
    }

    private Set<Integer> packetIds(Set<Class<? extends BedrockPacket>> types) {
        Set<Integer> ids = new java.util.HashSet<>();
        for (Class<? extends BedrockPacket> type : types) {
            try {
                ids.add(codecs.full().getPacketDefinition(type).getId());
            } catch (RuntimeException e) {
                // Not in this protocol version.
            }
        }
        return Set.copyOf(ids);
    }

    // ------------------------------------------------------------------ routing

    /** Starts the first connection: the ticket target when switching, otherwise forced host / try list. */
    void connectInitial(TransferTickets.Ticket ticket) {
        client.setHandler(this);
        BeaconConfig config = proxy.config();
        if (ticket != null) {
            pendingNotice = ticket.notice();
            List<BackendServerImpl> order = new ArrayList<>();
            proxy.servers().get(ticket.server()).ifPresent(order::add);
            for (BackendServerImpl server : route(config.fallbackServers())) {
                if (!order.contains(server)) {
                    order.add(server);
                }
            }
            attempt(order.iterator(), null);
            return;
        }

        List<String> names = new ArrayList<>();
        String forced = config.forcedHosts().get(joinHost());
        if (forced != null) {
            names.add(forced);
        }
        names.addAll(config.tryServers());
        List<BackendServerImpl> candidates = route(names);
        ChooseInitialServerEvent event = new ChooseInitialServerEvent(this, candidates.isEmpty() ? null : candidates.getFirst());
        proxy.getEventManager().fire(event).thenAcceptAsync(chosen -> {
            List<BackendServerImpl> order = new ArrayList<>();
            chosen.getInitialServer().flatMap(server -> proxy.servers().get(server.getName())).ifPresent(order::add);
            for (BackendServerImpl candidate : candidates) {
                if (!order.contains(candidate)) {
                    order.add(candidate);
                }
            }
            attempt(order.iterator(), null);
        }, loop);
    }

    /**
     * Servers of {@code names} (servers or groups) this player may join, in routing order: reachable ones
     * first, then those the health check marked offline, as a last resort in case they just came back.
     * Servers in maintenance are left out unless the player may bypass it.
     */
    public List<BackendServerImpl> route(List<String> names) {
        List<BackendServerImpl> available = new ArrayList<>();
        List<BackendServerImpl> offline = new ArrayList<>();
        for (BackendServerImpl server : Router.expand(proxy.config(), proxy.servers(), names)) {
            if (mayJoin(server) && proxy.maintenance().isOpen(server.getName(), this)) {
                (server.getStatus().isAvailable() ? available : offline).add(server);
            }
        }
        available.addAll(offline);
        return available;
    }

    private boolean mayJoin(BackendServerImpl server) {
        return !server.getInfo().restricted() || hasPermission("beacon.server." + server.getName().toLowerCase(Locale.ROOT));
    }

    private void attempt(Iterator<BackendServerImpl> candidates, String lastError) {
        if (!connected) {
            return;
        }
        if (!candidates.hasNext()) {
            LOGGER.info("{} could not join any server{}", getName(), lastError == null ? "" : " (last error: " + lastError + ")");
            disconnect(proxy.config().messages().get("no-server-available"));
            return;
        }
        BackendServerImpl target = candidates.next();
        proxy.getEventManager().fire(new ServerPreConnectEvent(this, target)).thenAcceptAsync(event -> {
            if (!connected) {
                return;
            }
            if (event.isCancelled()) {
                attempt(candidates, lastError);
                return;
            }
            BackendServerImpl chosen = proxy.servers().get(event.getTarget().getName()).orElse(target);
            BackendConnection connection = openBackend(chosen);
            connection.ready().whenComplete((ignored, error) -> {
                if (error == null) {
                    return;
                }
                if (backend == connection) {
                    backend = null;
                }
                String reason = error.getMessage();
                LOGGER.info("{} could not connect to {}: {}", getName(), chosen.getName(), reason);
                loop.execute(() -> attempt(candidates, reason));
            });
        }, loop);
    }

    /**
     * What a NetherNet connection to {@code server} presents for this player: the key the forged login is
     * signed with (the server refuses a login whose key the connection does not present), in a token
     * naming the player. Null for RakNet servers, or if the token cannot be signed.
     */
    private OperatorIdentity netherIdentityFor(BackendServerImpl server) {
        if (server.getInfo().transport() != ServerTransport.NETHERNET) {
            return null;
        }
        try {
            KeyPair keys = proxy.forger().keyPair();
            String domain = proxy.config().netherNet().identityDomain();
            return new OperatorIdentity(keys.getPrivate(), keys.getPublic(), null, domain)
                    .forPlayer(identity.xuid() == null ? "" : identity.xuid(), identity.name());
        } catch (JoseException e) {
            LOGGER.warn("Cannot sign the NetherNet identity of {} for {}: {}", identity.name(), server.getName(),
                    e.getMessage());
            return null;
        }
    }

    private BackendConnection openBackend(BackendServerImpl server) {
        BeaconConfig config = proxy.config();
        backend = BackendConnection.open(server, codecs,
                proxy.forger().forge(identity, codecs.protocolVersion(), address, config.forwarding()),
                proxy.forger().keyPair().getPrivate(), netherIdentityFor(server), loop, proxy.transport(),
                config.network().connectTimeoutMillis(), this);
        return backend;
    }

    @Override
    public CompletableFuture<ConnectResult> connect(BackendServer target) {
        return connect(target, null);
    }

    /** Moves the player to {@code target}; {@code notice}, when set, is shown once they arrive. */
    public CompletableFuture<ConnectResult> connect(BackendServer target, String notice) {
        CompletableFuture<ConnectResult> result = new CompletableFuture<>();
        loop.execute(() -> {
            if (!connected) {
                result.complete(ConnectResult.of(ConnectResult.Status.PLAYER_DISCONNECTED));
                return;
            }
            if (!joined || switching || fastTransfer != null) {
                result.complete(ConnectResult.of(ConnectResult.Status.IN_PROGRESS));
                return;
            }
            if (currentServer != null && currentServer.getName().equalsIgnoreCase(target.getName())) {
                result.complete(ConnectResult.of(ConnectResult.Status.ALREADY_CONNECTED));
                return;
            }
            proxy.getEventManager().fire(new ServerPreConnectEvent(this, target)).thenAcceptAsync(event -> {
                if (event.isCancelled()) {
                    result.complete(ConnectResult.of(ConnectResult.Status.CANCELLED));
                    return;
                }
                Optional<BackendServerImpl> server = proxy.servers().get(event.getTarget().getName());
                if (server.isEmpty()) {
                    result.complete(new ConnectResult(ConnectResult.Status.SERVER_UNREACHABLE, "unknown server"));
                    return;
                }
                switchWhenReachable(server.get(), notice, result);
            }, loop);
        });
        return result;
    }

    /** Checks the target answers before sending the player away, so nobody is sent to a dead server. */
    private void switchWhenReachable(BackendServerImpl target, String notice, CompletableFuture<ConnectResult> result) {
        BeaconConfig config = proxy.config();
        proxy.pinger().ping(target.getInfo(), Duration.ofMillis(config.healthCheck().timeoutMillis()))
                .thenAcceptAsync(status -> {
                    target.setStatus(status);
                    if (!connected) {
                        result.complete(ConnectResult.of(ConnectResult.Status.PLAYER_DISCONNECTED));
                    } else if (status.state() != ServerStatus.State.ONLINE) {
                        result.complete(new ConnectResult(ConnectResult.Status.SERVER_UNREACHABLE,
                                config.messages().get("server-unreachable", "server", target.getName())));
                    } else if (switching || fastTransfer != null) {
                        result.complete(ConnectResult.of(ConnectResult.Status.IN_PROGRESS));
                    } else {
                        switchTo(target, notice);
                        result.complete(ConnectResult.of(ConnectResult.Status.SUCCESS));
                    }
                }, loop);
    }

    private void switchTo(BackendServerImpl target, String notice) {
        Boolean from = currentServer == null ? null : currentServer.chunkMode();
        Boolean to = target.chunkMode();
        String fromBuild = currentServer == null ? null : currentServer.software();
        if (tracker != null && fromBuild != null && target.software() != null && !fromBuild.equals(target.software())) {
            // Different builds number blocks and send chunks their own way; the client keeps the first server's.
            LOGGER.info("{} reconnects to {}: it runs {}, {} runs {}", getName(), target.getName(), target.software(),
                    currentServer.getName(), fromBuild);
        } else if (tracker != null && from != null && to != null && !from.equals(to)) {
            // The client does not replace a chunk sent one way with one sent the other way: it would keep
            // the old server's chunks. Only a reconnect clears them.
            LOGGER.info("{} reconnects to {}: it sends chunks differently from {} (different PowerNukkitX versions?)",
                    getName(), target.getName(), currentServer.getName());
        } else if (tracker != null && tracker.clientRuntimeId >= 0 && fastTransfer == null && backend != null && backend.isReady()) {
            LOGGER.info("{} is switching to {} (fast)", getName(), target.getName());
            fastTransfer = new FastTransfer(target, notice);
            return;
        }
        reconnectTo(target, notice);
    }

    /** Switches by sending the client back to the proxy, which routes it to {@code target}. */
    private void reconnectTo(BackendServerImpl target, String notice) {
        BeaconConfig config = proxy.config();
        InetSocketAddress reconnect = reconnectAddress(config);
        switching = true;
        proxy.tickets().issue(ticketKey(), new TransferTickets.Ticket(target.getName(), notice,
                System.currentTimeMillis() + config.transfer().ticketLifetimeSeconds() * 1000L));

        TransferPacket transfer = new TransferPacket();
        transfer.setServerAddress(reconnect.getHostString());
        transfer.setServerPort(reconnect.getPort());
        client.sendImmediately(transfer);

        if (backend != null) {
            backend.close("Switching servers");
            backend = null;
        }
        leaveCurrentServer();
        LOGGER.info("{} is switching to {}", getName(), target.getName());
        loop.schedule(() -> {
            if (connected) {
                disconnect(config.messages().get("server-unreachable", "server", target.getName()));
            }
        }, SWITCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /** Address the client reconnects to: configured public address, else the one the client joined with. */
    private InetSocketAddress reconnectAddress(BeaconConfig config) {
        String configured = config.transfer().publicAddress();
        InetSocketAddress parsed = parseHostPort(configured.isEmpty() ? identity.serverAddress() : configured,
                config.listener().port());
        if (parsed != null) {
            return parsed;
        }
        LOGGER.warn("Cannot tell which address {} used to join; set transfer.public-address in config.yml",
                getName());
        return InetSocketAddress.createUnresolved(config.listener().host(), config.listener().port());
    }

    static InetSocketAddress parseHostPort(String value, int defaultPort) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String host = value.trim();
        int port = defaultPort;
        int colon = host.lastIndexOf(':');
        if (colon > 0 && host.indexOf(':') == colon) {
            try {
                port = Integer.parseInt(host.substring(colon + 1));
            } catch (NumberFormatException e) {
                return null;
            }
            host = host.substring(0, colon);
        } else if (host.startsWith("[") && host.contains("]:")) {
            int end = host.indexOf("]:");
            try {
                port = Integer.parseInt(host.substring(end + 2));
            } catch (NumberFormatException e) {
                return null;
            }
            host = host.substring(1, end);
        }
        if (host.isEmpty() || port < 1 || port > 65535) {
            return null;
        }
        return InetSocketAddress.createUnresolved(host, port);
    }

    /** Key of this player's transfer ticket: the XUID when verified, otherwise name and IP. */
    String ticketKey() {
        return ticketKey(identity, address);
    }

    static String ticketKey(Identity identity, InetSocketAddress address) {
        if (identity.authenticated()) {
            return "xuid:" + identity.xuid();
        }
        String ip = address.getAddress() == null ? address.getHostString() : address.getAddress().getHostAddress();
        return "name:" + identity.name().toLowerCase(Locale.ROOT) + "@" + ip;
    }

    private String joinHost() {
        InetSocketAddress join = parseHostPort(identity.serverAddress(), 0);
        return join == null ? "" : join.getHostString().toLowerCase(Locale.ROOT);
    }

    private void leaveCurrentServer() {
        BackendServerImpl server = currentServer;
        if (server != null) {
            server.removePlayer(this);
            currentServer = null;
        }
    }

    // ------------------------------------------------------------------ backend callbacks

    @Override
    public void onBackendReady(BackendConnection connection, BedrockPacketWrapper loginSuccess) {
        FastTransfer fast = fastTransfer;
        if (fast != null && connection == fast.connection) {
            fast.onLoggedIn();
            return;
        }
        if (connection != backend || !connected) {
            connection.close("Superseded");
            return;
        }
        BackendServerImpl server = connection.server();
        currentServer = server;
        server.addPlayer(this);
        joined = true;

        client.forward(loginSuccess);
        client.flush();
        BedrockPacketWrapper pending;
        while ((pending = pendingToBackend.poll()) != null) {
            try {
                connection.forward(pending);
            } finally {
                pending.release();
            }
        }
        connection.flush();

        LOGGER.info("{} connected to {}", getName(), server.getName());
        proxy.getEventManager().fire(new ServerConnectedEvent(this, server, Optional.empty()));
    }

    @Override
    public void onBackendPacket(BackendConnection connection, BedrockPacketWrapper wrapper) {
        FastTransfer fast = fastTransfer;
        if (fast != null && connection == fast.connection && fast.handle(wrapper)) {
            return;
        }
        if (connection != backend) {
            return;
        }
        deliverToClient(wrapper);
    }

    /** A packet of the current server on its way to the client, with the proxy commands added to the list. */
    private void deliverToClient(BedrockPacketWrapper wrapper) {
        if (wrapper.getPacketId() == availableCommandsId()) {
            AvailableCommandsPacket commands = decodeCommands(wrapper);
            if (commands != null) {
                CommandTree.inject(commands, proxy.getCommandManager().entries(),
                        command -> command.permission() == null || hasPermission(command.permission()),
                        Stream.concat(proxy.config().groups().keySet().stream(),
                                proxy.servers().all().stream().filter(this::mayJoin).map(BackendServerImpl::getName)).toList());
                client.send(commands);
                return;
            }
        }
        relayToClient(wrapper);
    }

    /** Relays a server packet, swapping entity ids and noting what it shows when fast switching is on. */
    private void relayToClient(BedrockPacketWrapper wrapper) {
        int id = wrapper.getPacketId();
        if (tracker != null && id == codecs.full().getPacketDefinition(LevelChunkPacket.class).getId()) {
            // Servers of different versions send chunks differently: follow the one the client now gets.
            subChunkRequests = requestsSubChunks(wrapper);
            if (currentServer != null) {
                currentServer.setChunkMode(subChunkRequests);
            }
        }
        BedrockPacket decoded = null;
        boolean changed = false;
        if (swap != null && swappablePackets.contains(id) && swap.mayContain(wrapper.getPacketBuffer())) {
            decoded = decode(wrapper);
            changed = decoded != null && swap.rewrite(decoded);
        }
        if (tracker != null && trackedPackets.contains(id)) {
            if (decoded == null) {
                decoded = decode(wrapper);
            }
            if (decoded != null) {
                tracker.observe(decoded);
            }
        }
        if (changed) {
            client.send(decoded);
        } else {
            client.forward(wrapper);
        }
    }

    /** Decodes a packet relayed undecoded; null when it cannot be read. */
    private BedrockPacket decode(BedrockPacketWrapper wrapper) {
        if (wrapper.getPacket() != null && !(wrapper.getPacket() instanceof org.cloudburstmc.protocol.bedrock.packet.UnknownPacket)) {
            return wrapper.getPacket();
        }
        ByteBuf buffer = wrapper.getPacketBuffer().duplicate();
        try {
            buffer.skipBytes(wrapper.getHeaderLength());
            BedrockCodec codec = codecs.full();
            return codec.tryDecode(codec.createHelper(), buffer, wrapper.getPacketId(), PacketRecipient.CLIENT);
        } catch (Exception e) {
            LOGGER.debug("Cannot read packet {} for {}", wrapper.getPacketId(), getName(), e);
            return null;
        }
    }

    private int availableCommandsId() {
        return codecs.full().getPacketDefinition(AvailableCommandsPacket.class).getId();
    }

    /**
     * Decodes the server's command list, which is relayed undecoded like everything else. Returns null when
     * it cannot be read: the list is then relayed unchanged rather than costing the player the connection.
     */
    private AvailableCommandsPacket decodeCommands(BedrockPacketWrapper wrapper) {
        ByteBuf buffer = wrapper.getPacketBuffer().duplicate();
        try {
            buffer.skipBytes(wrapper.getHeaderLength());
            BedrockCodec codec = codecs.full();
            return (AvailableCommandsPacket) codec.tryDecode(codec.createHelper(), buffer, wrapper.getPacketId(),
                    PacketRecipient.CLIENT);
        } catch (Exception e) {
            LOGGER.debug("Cannot read the command list from {}; proxy commands are not suggested to {}",
                    currentServer == null ? "the server" : currentServer.getName(), getName(), e);
            return null;
        }
    }

    /**
     * The server {@code server} died: treat the player's connection to it as lost now, so the fallback moves
     * them without waiting for the connection to time out.
     */
    public void evacuate(BackendServerImpl server, String reason) {
        onLoop(() -> {
            BackendConnection current = backend;
            if (current != null && current.server() == server && current.isReady()) {
                current.close(reason);
                onBackendLost(current, reason, false);
            }
        });
    }

    @Override
    public void onBackendReadComplete(BackendConnection connection) {
        if (connection == backend) {
            client.flush();
        }
    }

    @Override
    public void onBackendTransfer(BackendConnection connection, BedrockPacketWrapper wrapper, TransferPacket transfer) {
        if (connection != backend) {
            return;
        }
        // A backend plugin sending the player to another server of this network: route it through the proxy
        // so the player keeps going through Beacon. The protocol library decodes the port as a signed short.
        int port = transfer.getServerPort() & 0xFFFF;
        Optional<BackendServerImpl> target = proxy.servers().all().stream()
                .filter(server -> sameAddress(server.getInfo().address(), transfer.getServerAddress(), port))
                .findFirst();
        if (target.isPresent()) {
            LOGGER.info("{} was transferred by {} to {}", getName(), connection.server().getName(), target.get().getName());
            connect(target.get());
        } else {
            client.forward(wrapper);
            client.flush();
        }
    }

    private static boolean sameAddress(InetSocketAddress server, String host, int port) {
        if (server.getPort() != port || host == null) {
            return false;
        }
        if (server.getHostString().equalsIgnoreCase(host)) {
            return true;
        }
        try {
            return server.getAddress() != null && server.getAddress().equals(InetAddress.getByName(host));
        } catch (UnknownHostException e) {
            return false;
        }
    }

    @Override
    public void onBackendLost(BackendConnection connection, String reason, boolean kicked) {
        FastTransfer fast = fastTransfer;
        if (fast != null && connection == fast.connection && connection != backend) {
            // The new server dropped the player before taking them over: they stay where they are.
            fast.fail(reason);
            return;
        }
        if (connection != backend) {
            return;
        }
        if (fast != null) {
            fast.abandon();
        }
        backend = null;
        BackendServerImpl server = connection.server();
        leaveCurrentServer();
        if (!connected || switching) {
            return;
        }
        LOGGER.info("{} {} {}: {}", getName(), kicked ? "was kicked from" : "lost connection to", server.getName(), reason);

        BeaconConfig config = proxy.config();
        BackendServerImpl fallback = null;
        if (config.fallback().enabled()) {
            fallback = route(config.fallbackServers()).stream()
                    .filter(candidate -> candidate != server && candidate.getStatus().isAvailable())
                    .findFirst().orElse(null);
        }
        String message = fallback != null
                ? config.messages().get("moved-to-fallback", "server", fallback.getName(), "reason", reason)
                : config.messages().get("kicked", "server", server.getName(), "reason", reason);
        KickedFromServerEvent event = new KickedFromServerEvent(this, server, reason, fallback, message);
        proxy.getEventManager().fire(event).thenAcceptAsync(result -> {
            if (!connected || switching) {
                return;
            }
            Optional<BackendServerImpl> redirect = result.getRedirectServer()
                    .flatMap(target -> proxy.servers().get(target.getName()));
            if (result.getAction() == KickedFromServerEvent.Action.REDIRECT && redirect.isPresent()) {
                proxy.rejoins().remember(this, server, !kicked);
                CompletableFuture<ConnectResult> switched = new CompletableFuture<>();
                switchWhenReachable(redirect.get(), result.getMessage(), switched);
                switched.thenAcceptAsync(outcome -> {
                    if (!outcome.isSuccessful() && connected && !switching) {
                        disconnect(config.messages().get("kicked", "server", server.getName(), "reason", reason));
                    }
                }, loop);
            } else {
                disconnect(result.getMessage());
            }
        }, loop);
    }

    // ------------------------------------------------------------------ client packets

    @Override
    public void handle(BedrockPacketWrapper wrapper) {
        BedrockPacket packet = wrapper.getPacket();
        if (locked && blockedWhileLocked(wrapper)) {
            return;
        }
        if (fastTransfer != null && fastTransfer.onClientPacket(wrapper)) {
            return;
        }
        if (packet instanceof CommandRequestPacket request && !request.isInternal() && runProxyCommand(request.getCommand())) {
            return;
        }
        if (tracker != null && wrapper.getPacketId() == codecs.full().getPacketDefinition(RequestChunkRadiusPacket.class).getId()
                && decode(wrapper) instanceof RequestChunkRadiusPacket radius) {
            chunkRadius = Math.max(2, Math.min(32, radius.getChunkRadius()));
        }
        forwardToBackend(wrapper);
        if (packet instanceof SetLocalPlayerAsInitializedPacket && !spawned) {
            spawned = true;
            if (pendingNotice != null) {
                sendMessage(pendingNotice);
                pendingNotice = null;
            }
        }
    }

    /** While locked, only /2fa goes through: other commands and chat never reach the server. */
    private boolean blockedWhileLocked(BedrockPacketWrapper wrapper) {
        if (wrapper.getPacket() instanceof CommandRequestPacket request) {
            String line = request.getCommand().startsWith("/") ? request.getCommand().substring(1) : request.getCommand();
            if (line.toLowerCase(Locale.ROOT).startsWith("2fa")) {
                return false;
            }
        } else if (wrapper.getPacketId() != codecs.full().getPacketDefinition(TextPacket.class).getId()) {
            return false;
        }
        sendMessage(proxy.config().messages().get("2fa-locked"));
        return true;
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
    }

    private void forwardToBackend(BedrockPacketWrapper wrapper) {
        if (backend != null && backend.isReady()) {
            if (swap != null && swappablePackets.contains(wrapper.getPacketId()) && swap.mayContain(wrapper.getPacketBuffer())) {
                BedrockPacket decoded = decodeFromClient(wrapper);
                if (decoded != null && swap.rewrite(decoded)) {
                    backend.send(decoded);
                    return;
                }
            }
            backend.forward(wrapper);
        } else if (!switching) {
            if (pendingToBackend.size() >= MAX_PENDING_PACKETS) {
                LOGGER.warn("{} sent too many packets while connecting", getName());
                disconnect("Too many packets");
                return;
            }
            pendingToBackend.add(wrapper.retain());
        }
    }

    private BedrockPacket decodeFromClient(BedrockPacketWrapper wrapper) {
        ByteBuf buffer = wrapper.getPacketBuffer().duplicate();
        try {
            buffer.skipBytes(wrapper.getHeaderLength());
            BedrockCodec codec = codecs.full();
            return codec.tryDecode(codec.createHelper(), buffer, wrapper.getPacketId(), PacketRecipient.SERVER);
        } catch (Exception e) {
            LOGGER.debug("Cannot read packet {} from {}", wrapper.getPacketId(), getName(), e);
            return null;
        }
    }

    // ------------------------------------------------------------------ fast server switch

    /**
     * Moves the player to another server without closing their connection, the way WaterdogPE does. The new
     * server is joined in the background while the player keeps playing on the old one; its StartGame takes
     * the player over. The old world is then cleared and the client goes through two dimension changes, the
     * first into a dimension it is not in (the client ignores a change to its own dimension), the second into
     * the new world: only that reloads the client's world. The new server's packets wait during the first
     * change and reach the client during the second. The switch ends once the client finished it and the
     * server spawned the player; entity ids are swapped from then on. Anything going wrong falls back to
     * {@link #reconnectTo}.
     */
    private final class FastTransfer {

        private enum Phase {
            /** Joining the new server; the player still plays on the old one. */
            CONNECTING,
            /** Logged in: resource packs are answered by the proxy until the new server's StartGame. */
            LOADING,
            /** Changing to the intermediate dimension; the new server's packets wait for the client. */
            FIRST_CHANGE,
            /** Changing into the new world; the client and the new server now talk to each other. */
            SECOND_CHANGE,
            /** The client is in the new world; waiting for the server to spawn the player. */
            DONE
        }

        /** Radius of the empty chunks shown during a dimension change, as in WaterdogPE. */
        private static final int EMPTY_CHUNK_RADIUS = 3;
        /** How far from the spawn the client waits during the first dimension change. */
        private static final float AWAY = 2000;
        /** First protocol (1.21.20) whose client reports its loading screens. */
        private static final int LOADING_SCREEN_PROTOCOL = 712;
        /** How long a change waits for the client's loading screen to close once acknowledged. */
        private static final long LOADING_SCREEN_WAIT_SECONDS = 5;

        private final BackendServerImpl target;
        private final String notice;
        private final BackendConnection connection;
        /** Limit of the whole switch once the new server took the player over; past it the player reconnects. */
        private static final long TAKEOVER_TIMEOUT_SECONDS = 20;

        private io.netty.util.concurrent.ScheduledFuture<?> timeout;
        private final long startedAt = System.nanoTime();
        /** What happened so far, logged when the switch fails. */
        private final StringBuilder trace = new StringBuilder();
        /** Ids of the packets the client sent since the takeover, with how many of each. */
        private final java.util.TreeMap<Integer, Integer> clientPackets = new java.util.TreeMap<>();
        /** The new server's packets received during the first dimension change. */
        private final ArrayDeque<BedrockPacketWrapper> held = new ArrayDeque<>();
        private Phase phase = Phase.CONNECTING;
        private long serverRuntimeId;
        private Vector3f spawn;
        private Vector2f rotation;
        private DimensionType targetDimension;
        /** The new server sent PLAYER_SPAWN. */
        private boolean spawned;
        /** Dimension changes sent so far; the client acknowledged the last one, and closed its loading screen. */
        private int changes;
        /** How the old server sent its chunks; the new one must do the same. */
        private final boolean oldChunkMode;
        private boolean changeAcked;
        private boolean screenClosed;

        FastTransfer(BackendServerImpl target, String notice) {
            this.target = target;
            this.oldChunkMode = subChunkRequests;
            this.notice = notice;
            BeaconConfig config = proxy.config();
            this.connection = BackendConnection.open(target, codecs,
                    proxy.forger().forge(identity, codecs.protocolVersion(), address, config.forwarding()),
                    proxy.forger().keyPair().getPrivate(), netherIdentityFor(target), loop, proxy.transport(),
                    config.network().connectTimeoutMillis(), ProxiedPlayer.this);
            this.timeout = loop.schedule(() -> fail("timed out"), config.transfer().fastTimeoutSeconds(), TimeUnit.SECONDS);
            connection.ready().whenComplete((ignored, error) -> {
                if (error != null) {
                    loop.execute(() -> fail(error.getMessage()));
                }
            });
        }

        void onLoggedIn() {
            if (fastTransfer != this || !connected) {
                connection.close("Superseded");
                return;
            }
            note("logged in");
            phase = Phase.LOADING;
        }

        /** A packet of the client; true when it was dealt with here. */
        boolean onClientPacket(BedrockPacketWrapper wrapper) {
            if (phase == Phase.CONNECTING || phase == Phase.LOADING) {
                return false;
            }
            clientPackets.merge(wrapper.getPacketId(), 1, Integer::sum);
            // Until the client heads into the new world, what it does belongs to no server.
            boolean ours = phase == Phase.FIRST_CHANGE;
            if (wrapper.getPacketId() == codecs.full().getPacketDefinition(PlayerActionPacket.class).getId()
                    && decodeFromClient(wrapper) instanceof PlayerActionPacket action) {
                note("client action " + action.getAction());
                if (action.getAction() == PlayerActionType.CHANGE_DIMENSION_ACK) {
                    changeAcked = true;
                    advance();
                    return true;
                }
                if (action.getAction() == PlayerActionType.RESPAWN) {
                    // The client respawns after a dimension change it took for a respawn: finish it here,
                    // the new server has no respawn going on and would leave the player frozen.
                    RespawnPacket ready = new RespawnPacket();
                    ready.setPosition(spawn);
                    ready.setState(PlayerRespawnState.READY_TO_SPAWN);
                    ready.setPlayerRuntimeId(tracker.clientRuntimeId);
                    client.send(ready);
                    client.flush();
                    return true;
                }
            } else if (wrapper.getPacketId() == codecs.full().getPacketDefinition(ServerboundLoadingScreenPacket.class).getId()
                    && decodeFromClient(wrapper) instanceof ServerboundLoadingScreenPacket screen) {
                note("client loading screen " + screen.getType());
                if (screen.getType() == ServerboundLoadingScreenPacketType.END_LOADING_SCREEN) {
                    screenClosed = true;
                    advance();
                }
                return ours;
            } else if (phase == Phase.FIRST_CHANGE
                    && wrapper.getPacketId() == codecs.full().getPacketDefinition(SubChunkRequestPacket.class).getId()
                    && decodeFromClient(wrapper) instanceof SubChunkRequestPacket request) {
                // The intermediate dimension is the proxy's: its sub-chunks are all air. A late request for the
                // old world is dropped: answering it would put air into the new world's chunks.
                if (request.getDimensionType().equals(tracker.dimension)) {
                    client.send(airSubChunks(request));
                    client.flush();
                }
                return true;
            }
            return ours;
        }

        /**
         * Moves on once the client is through the current dimension change. Since 1.21.20 it acknowledges
         * a change as its loading screen opens, sometimes not at all, and ignores another change until that
         * screen closed: the closed screen ends a change. Should the screen never report closing after an
         * acknowledgement, the change goes on anyway.
         */
        private void advance() {
            boolean screens = codecs.protocolVersion() >= LOADING_SCREEN_PROTOCOL;
            if (screens && screenClosed) {
                // The closed screen is what counts: the client does not always acknowledge the last change.
                onDimensionChanged();
                return;
            }
            if (!changeAcked) {
                return;
            }
            if (screens) {
                int awaited = changes;
                loop.schedule(() -> {
                    if (fastTransfer == this && changes == awaited && !screenClosed) {
                        note("loading screen still open, going on");
                        screenClosed = true;
                        advance();
                    }
                }, LOADING_SCREEN_WAIT_SECONDS, TimeUnit.SECONDS);
                return;
            }
            onDimensionChanged();
        }

        /** A packet of the new server; true when it was dealt with here. */
        boolean handle(BedrockPacketWrapper wrapper) {
            if (phase == Phase.CONNECTING) {
                return true;
            }
            if (phase == Phase.LOADING) {
                // Nothing of the login sequence reaches the client: it is already in game.
                switch (decode(wrapper)) {
                    case ResourcePacksInfoPacket ignored -> respond(ResourcePackResponse.DOWNLOADING_FINISHED);
                    case ResourcePackStackPacket ignored -> respond(ResourcePackResponse.RESOURCE_PACK_STACK_FINISHED);
                    case StartGamePacket start -> begin(start);
                    case null -> {
                        if (wrapper.getPacketId() == codecs.full().getPacketDefinition(StartGamePacket.class).getId()) {
                            fail("cannot read the new server's StartGame");
                        }
                    }
                    default -> {
                    }
                }
                return true;
            }
            if (wrapper.getPacketId() == codecs.full().getPacketDefinition(LevelChunkPacket.class).getId()) {
                boolean requested = requestsSubChunks(wrapper);
                target.setChunkMode(requested);
                if (requested != oldChunkMode) {
                    fail("the new server sends its chunks " + (requested ? "in sub-chunk request mode" : "whole")
                            + ", unlike the old one; the client would keep the old world's chunks");
                    return true;
                }
            }
            boolean playerSpawn = wrapper.getPacketId() == codecs.full().getPacketDefinition(PlayStatusPacket.class).getId()
                    && decode(wrapper) instanceof PlayStatusPacket status && status.getStatus() == PlayStatus.PLAYER_SPAWN;
            boolean hold = phase == Phase.FIRST_CHANGE;
            if (hold) {
                held.add(wrapper.retain());
            }
            if (playerSpawn) {
                note("server spawned the player");
                spawned = true;
                finish();
            }
            return hold;
        }

        private void respond(ResourcePackResponse response) {
            note("resource packs: " + response);
            ResourcePackClientResponsePacket packet = new ResourcePackClientResponsePacket();
            packet.setResponse(response);
            connection.send(packet);
        }

        /** The new server's world description: it takes the player over, and the client's world is reloaded. */
        private void begin(StartGamePacket start) {
            String differences = tracker.lock == null ? null : tracker.lock.differences(StartGameLock.of(start));
            if (differences != null) {
                // Reconnecting gives the client a fresh StartGame; a fast switch would corrupt its world.
                fail("the new server is not compatible with the first one: " + differences);
                return;
            }
            serverRuntimeId = start.getRuntimeID();
            spawn = start.getPosition();
            rotation = start.getRotation();
            targetDimension = start.getSettings().getSpawnSettings().getDimension();
            note("StartGame, dimension " + targetDimension.getValue() + " from " + (tracker.dimension == null ? "?" : tracker.dimension.getValue()));
            // Past this point the player cannot stay on the old server: give the client time for both changes.
            timeout.cancel(false);
            timeout = loop.schedule(() -> fail("timed out"), TAKEOVER_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            BackendConnection old = backend;
            backend = connection;
            if (old != null) {
                old.close("Switching servers");
            }
            leaveCurrentServer();
            currentServer = target;
            target.addPlayer(ProxiedPlayer.this);

            EntityIdSwap ids = new EntityIdSwap(tracker.clientRuntimeId, tracker.clientUniqueId,
                    start.getRuntimeID(), start.getEntityID());
            swap = ids.isIdentity() ? null : ids;

            tracker.clear().forEach(client::send);
            // DEFAULT means the world's game type, which the client took from the first server.
            GameType gameType = start.getGameType() == GameType.DEFAULT ? start.getSettings().getGameType() : start.getGameType();
            SetPlayerGameTypePacket mode = new SetPlayerGameTypePacket();
            mode.setPlayerGameType(gameType);
            client.send(mode);
            SetDifficultyPacket difficulty = new SetDifficultyPacket();
            difficulty.setDifficulty(start.getSettings().getGameDifficulty().ordinal());
            client.send(difficulty);
            GameRulesChangedPacket rules = new GameRulesChangedPacket();
            rules.getRulesData().getRulesList().addAll(start.getSettings().getRuleData().getRulesList());
            client.send(rules);
            SetTimePacket time = new SetTimePacket();
            time.setTime((int) start.getLevelCurrentTime());
            client.send(time);

            RequestChunkRadiusPacket radius = new RequestChunkRadiusPacket();
            radius.setChunkRadius(chunkRadius);
            radius.setMaxChunkRadius(chunkRadius);
            connection.send(radius);

            DimensionType current = tracker.dimension == null ? OVERWORLD : tracker.dimension;
            DimensionType first = !current.equals(targetDimension) ? targetDimension
                    : current.equals(OVERWORLD) ? NETHER : OVERWORLD;
            tracker.dimension = first;
            phase = Phase.FIRST_CHANGE;
            if (!first.equals(targetDimension)) {
                Vector3f away = spawn.add(AWAY, 0, AWAY);
                movePlayer(away);
                changeDimension(first, away, true);
                // The client keeps the loading screen of a dimension change up until it is told it spawned,
                // as Spectrum does; the real spawn comes from the new server in the second change.
                PlayStatusPacket spawned = new PlayStatusPacket();
                spawned.setStatus(PlayStatus.PLAYER_SPAWN);
                client.send(spawned);
                client.flush();
            } else {
                // Already another dimension: one change is enough, and the new server's chunks fill it.
                movePlayer(spawn);
                changeDimension(first, spawn, false);
                onDimensionChanged();
            }
        }

        /** The client finished a dimension change. */
        private void onDimensionChanged() {
            if (phase == Phase.FIRST_CHANGE) {
                if (!targetDimension.equals(tracker.dimension)) {
                    movePlayer(spawn.sub(AWAY, 0, AWAY));
                    tracker.dimension = targetDimension;
                    // No made-up chunks in the real world: the new server's own chunks, held until now, fill it.
                    // Empty ones would be sent the old server's way and stick when the new one differs.
                    changeDimension(targetDimension, spawn, false);
                }
                phase = Phase.SECOND_CHANGE;
                BedrockPacketWrapper wrapper;
                while ((wrapper = held.poll()) != null) {
                    try {
                        deliverToClient(wrapper);
                    } finally {
                        wrapper.release();
                    }
                }
                client.flush();
            } else if (phase == Phase.SECOND_CHANGE) {
                stopSounds();
                movePlayer(spawn);
                client.flush();
                phase = Phase.DONE;
                finish();
            }
        }

        private void movePlayer(Vector3f position) {
            MovePlayerPacket move = new MovePlayerPacket();
            move.setPlayerRuntimeID(tracker.clientRuntimeId);
            move.setPosition(position);
            move.setRotation(Vector3f.from(rotation.getX(), rotation.getY(), rotation.getY()));
            move.setPositionMode(PositionMode.RESPAWN);
            client.send(move);
        }

        /** A dimension change as WaterdogPE sends it: empty chunks to land on, and the server's acknowledgement. */
        private void changeDimension(DimensionType dimension, Vector3f position, boolean chunks) {
            note("dimension change to " + dimension.getValue() + (chunks ? " with empty chunks" : ""));
            changes++;
            changeAcked = false;
            screenClosed = false;
            ChangeDimensionPacket change = new ChangeDimensionPacket();
            change.setDimension(dimension);
            change.setPosition(position);
            // Not a respawn: with it set the client goes on to respawn the player and waits for the server to
            // finish that, which a living player's server never does. PowerNukkitX and Spectrum leave it off.
            change.setRespawn(false);
            client.send(change);
            // The client plays the portal sound on dimension changes.
            stopSounds();
            if (chunks) {
                NetworkChunkPublisherUpdatePacket publisher = new NetworkChunkPublisherUpdatePacket();
                publisher.setNewPositionForView(position.toInt());
                publisher.setNewRadiusForView(EMPTY_CHUNK_RADIUS << 4);
                client.send(publisher);
                int centerX = position.getFloorX() >> 4;
                int centerZ = position.getFloorZ() >> 4;
                for (int x = -EMPTY_CHUNK_RADIUS; x <= EMPTY_CHUNK_RADIUS; x++) {
                    for (int z = -EMPTY_CHUNK_RADIUS; z <= EMPTY_CHUNK_RADIUS; z++) {
                        client.send(emptyChunkPacket(centerX + x, centerZ + z, dimension, subChunkRequests));
                    }
                }
            }
            // The client only completes a dimension change once the server acknowledged it.
            PlayerActionPacket ack = new PlayerActionPacket();
            ack.setPlayerRuntimeID(tracker.clientRuntimeId);
            ack.setAction(PlayerActionType.CHANGE_DIMENSION_ACK);
            ack.setBlockPosition(Vector3i.ZERO);
            ack.setResultPos(Vector3i.ZERO);
            client.send(ack);
        }

        private void stopSounds() {
            StopSoundPacket stop = new StopSoundPacket();
            stop.setSoundName("*");
            stop.setStopAllSounds(true);
            client.send(stop);
        }

        /** Ends the switch once the client is in the new world and the server spawned the player. */
        private void finish() {
            if (fastTransfer != this || phase != Phase.DONE || !spawned) {
                return;
            }
            timeout.cancel(false);
            fastTransfer = null;
            SetLocalPlayerAsInitializedPacket initialized = new SetLocalPlayerAsInitializedPacket();
            initialized.setPlayerID(serverRuntimeId);
            connection.send(initialized);
            LOGGER.info("{} connected to {} (fast switch, {} ms)", getName(), target.getName(), elapsedMillis());
            if (notice != null) {
                sendMessage(notice);
            }
            proxy.getEventManager().fire(new ServerConnectedEvent(ProxiedPlayer.this, target, Optional.empty()));
        }

        /** Gives up on the fast switch: the player reconnects instead, which always works. */
        void fail(String reason) {
            if (fastTransfer != this) {
                return;
            }
            fastTransfer = null;
            timeout.cancel(false);
            releaseHeld();
            LOGGER.warn("Fast switch of {} to {} failed ({}) in phase {} after {} ms; reconnecting instead. Steps:{}; "
                            + "client packets since the takeover (id=count): {}", getName(), target.getName(), reason, phase,
                    elapsedMillis(), trace.isEmpty() ? " none" : trace, clientPackets);
            if (connection != backend) {
                connection.close("Fast switch failed");
            }
            if (connected) {
                reconnectTo(target, notice);
            }
        }

        /** The player's server connection was lost: the usual fallback takes over. */
        void abandon() {
            timeout.cancel(false);
            fastTransfer = null;
            releaseHeld();
            if (connection != backend) {
                connection.close("Switch cancelled");
            }
        }

        private long elapsedMillis() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        }

        private void note(String step) {
            trace.append(" [+").append(elapsedMillis()).append(" ms] ").append(step);
            LOGGER.debug("Fast switch of {}: {}", getName(), step);
        }

        private void releaseHeld() {
            BedrockPacketWrapper wrapper;
            while ((wrapper = held.poll()) != null) {
                wrapper.release();
            }
        }
    }

    private static final DimensionType OVERWORLD = DimensionType.from(0);
    private static final DimensionType NETHER = DimensionType.from(1);
    private static final ByteBuf EMPTY_OVERWORLD_CHUNK = emptyChunk(24);
    private static final ByteBuf EMPTY_NETHER_CHUNK = emptyChunk(8);
    private static final ByteBuf EMPTY_END_CHUNK = emptyChunk(16);

    /** An empty chunk to land on during a dimension change, sent the way the server sends its chunks. */
    /**
     * Reads from a chunk's header whether its sub-chunks are to be requested, without decoding it: chunk x, z,
     * dimension, sub-chunk count, then the request limit, present only in request mode.
     */
    private boolean requestsSubChunks(BedrockPacketWrapper wrapper) {
        ByteBuf buffer = wrapper.getPacketBuffer().duplicate();
        try {
            buffer.skipBytes(wrapper.getHeaderLength());
            return requestsSubChunks(buffer);
        } catch (RuntimeException e) {
            return subChunkRequests;
        }
    }

    static boolean requestsSubChunks(ByteBuf chunk) {
        for (int i = 0; i < 4; i++) {
            VarInts.readUnsignedInt(chunk);
        }
        return chunk.readBoolean();
    }

    static LevelChunkPacket emptyChunkPacket(int x, int z, DimensionType dimension, boolean subChunkRequests) {
        LevelChunkPacket chunk = new LevelChunkPacket();
        chunk.setChunkX(x);
        chunk.setChunkZ(z);
        chunk.setDimension(dimension);
        if (subChunkRequests) {
            // The client sticks to how the server sends chunks: mixing both modes stalls it.
            // A request limit of 0 tells it there is no sub-chunk to ask for.
            chunk.setSubChunksCount(0);
            chunk.setClientNeedsToRequestSubChunks(true);
            chunk.setClientRequestSubChunkLimit(0);
            chunk.setSerializedChunkData(emptyChunkColumn(dimension));
        } else {
            chunk.setSubChunksCount(1);
            chunk.setSerializedChunkData(emptyChunk(dimension));
        }
        return chunk;
    }

    /** Answers a sub-chunk request of the intermediate dimension, as WaterdogPE does: nothing but air. */
    static SubChunkPacket airSubChunks(SubChunkRequestPacket request) {
        SubChunkPacket response = new SubChunkPacket();
        response.setDimensionType(request.getDimensionType());
        response.setCacheEnabled(false);
        response.setCenterPos(request.getCenterPos());
        List<Vector3i> offsets = request.getSubChunkPosOffsetList().isEmpty()
                ? List.of(Vector3i.ZERO) : request.getSubChunkPosOffsetList();
        for (Vector3i offset : offsets) {
            SubChunkHeightmapData heightMap = new SubChunkHeightmapData();
            heightMap.setHeightMapType(HeightMapDataType.NO_DATA);
            heightMap.setRenderHeightMapType(HeightMapDataType.NO_DATA);
            SubChunkPacketData data = new SubChunkPacketData();
            data.setSubChunkPosOffset(offset);
            data.setSubChunkRequestResult(SubChunkRequestResult.SUCCESS_ALL_AIR);
            data.setHeightMapData(heightMap);
            response.getSubChunkData().add(data);
        }
        return response;
    }

    private static ByteBuf emptyChunk(DimensionType dimension) {
        ByteBuf chunk = switch (dimension.getValue()) {
            case 1 -> EMPTY_NETHER_CHUNK;
            case 2 -> EMPTY_END_CHUNK;
            default -> EMPTY_OVERWORLD_CHUNK;
        };
        return chunk.duplicate();
    }

    /** An empty chunk sent in sub-chunk request mode: only its biomes and border blocks, no sub-chunk. */
    private static ByteBuf emptyChunkColumn(DimensionType dimension) {
        // A slice, not skipBytes: the codec writes a buffer up to its writer index from its reader index.
        ByteBuf chunk = emptyChunk(dimension);
        return chunk.slice(2, chunk.readableBytes() - 2);
    }

    /**
     * An empty chunk the client accepts, the one WaterdogPE sends: a single air sub-chunk, then the biomes,
     * one section per 16 blocks of the dimension's height, then no border blocks.
     */
    private static ByteBuf emptyChunk(int biomeSections) {
        ByteBuf buffer = Unpooled.buffer();
        buffer.writeByte(8); // sub-chunk version
        buffer.writeByte(0); // no block storage: all air
        buffer.writeByte((1 << 1) | 1); // biomes: one bit per block, runtime ids
        buffer.writeZero(512); // 4096 blocks, 32 per word
        buffer.writeByte(2); // palette size 1 (zigzag varint)
        buffer.writeByte(0); // biome 0
        for (int i = 1; i < biomeSections; i++) {
            buffer.writeByte((127 << 1) | 1); // same biomes as the section below
        }
        buffer.writeByte(0); // no border blocks
        return Unpooled.unreleasableBuffer(buffer.asReadOnly());
    }

    @Override
    public void onReadComplete() {
        if (backend != null) {
            backend.flush();
        }
    }

    /**
     * Runs a proxy command the player typed. Commands the player has no permission for are left to the
     * backend, so a proxy command never hides a server command of the same name from regular players.
     */
    private boolean runProxyCommand(String line) {
        String trimmed = line.startsWith("/") ? line.substring(1).trim() : line.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        String name = trimmed.split(" ", 2)[0].toLowerCase(Locale.ROOT);
        Optional<Command> command = proxy.getCommandManager().getCommand(name);
        if (command.isEmpty()) {
            return false;
        }
        String permission = command.get().permission();
        if (permission != null && !hasPermission(permission)) {
            return false;
        }
        proxy.blockingExecutor().execute(() -> proxy.getCommandManager().execute(this, trimmed));
        return true;
    }

    @Override
    public void onDisconnect(String reason) {
        if (!connected) {
            return;
        }
        connected = false;
        if (backend != null) {
            backend.close("Player disconnected");
            backend = null;
        }
        leaveCurrentServer();
        pendingToBackend.forEach(ReferenceCountUtil::safeRelease);
        pendingToBackend.clear();
        proxy.removePlayer(this);
        if (switching) {
            LOGGER.debug("{} left to switch servers", getName());
        } else {
            LOGGER.info("{} disconnected: {}", getName(), reason);
        }
        proxy.getEventManager().fire(new DisconnectEvent(this, reason, switching));
    }

    // ------------------------------------------------------------------ Player API

    boolean hasJoined() {
        return joined;
    }

    /** Whether the player was sent away to switch servers and is about to reconnect. */
    public boolean isSwitching() {
        return switching;
    }

    public Identity identity() {
        return identity;
    }

    @Override
    public String getName() {
        return identity.name();
    }

    @Override
    public UUID getUniqueId() {
        return identity.uuid();
    }

    @Override
    public String getXuid() {
        return identity.xuid();
    }

    @Override
    public boolean isAuthenticated() {
        return identity.authenticated();
    }

    @Override
    public InetSocketAddress getAddress() {
        return address;
    }

    @Override
    public int getProtocolVersion() {
        return codecs.protocolVersion();
    }

    @Override
    public String getMinecraftVersion() {
        String version = identity.gameVersion();
        return version.isEmpty() ? codecs.minecraftVersion() : version;
    }

    @Override
    public String getDeviceOs() {
        return identity.deviceOs();
    }

    @Override
    public String getJoinAddress() {
        return identity.serverAddress();
    }

    @Override
    public long getPing() {
        return client.ping();
    }

    @Override
    public Optional<BackendServer> getCurrentServer() {
        return Optional.ofNullable(currentServer);
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public boolean hasPermission(String permission) {
        // A locked account has no rights until it proves who it is.
        return !locked && proxy.getPermissionProvider().hasPermission(this, permission);
    }

    @Override
    public void disconnect(String reason) {
        onLoop(() -> {
            if (!connected) {
                return;
            }
            if (backend != null) {
                backend.close("Player disconnected");
                backend = null;
            }
            leaveCurrentServer();
            client.disconnect(reason);
        });
    }

    @Override
    public void sendMessage(String message) {
        sendText(TextPacketType.RAW, message);
    }

    @Override
    public void sendPopup(String message) {
        sendText(TextPacketType.POPUP, message);
    }

    @Override
    public void sendTip(String message) {
        sendText(TextPacketType.TIP, message);
    }

    @Override
    public void sendTitle(String title, String subtitle, int fadeInTicks, int stayTicks, int fadeOutTicks) {
        onLoop(() -> {
            client.send(title(SetTitlePacket.TitleType.TIMES, "", fadeInTicks, stayTicks, fadeOutTicks));
            if (subtitle != null && !subtitle.isEmpty()) {
                client.send(title(SetTitlePacket.TitleType.SUBTITLE, subtitle, fadeInTicks, stayTicks, fadeOutTicks));
            }
            client.send(title(SetTitlePacket.TitleType.TITLE, title, fadeInTicks, stayTicks, fadeOutTicks));
            client.flush();
        });
    }

    private static SetTitlePacket title(SetTitlePacket.TitleType type, String text, int fadeIn, int stay, int fadeOut) {
        SetTitlePacket packet = new SetTitlePacket();
        packet.setTitleType(type);
        packet.setTitleText(text);
        packet.setFadeInTime(fadeIn);
        packet.setStayTime(stay);
        packet.setFadeOutTime(fadeOut);
        packet.setXuid("");
        packet.setPlatformOnlineId("");
        return packet;
    }

    private void sendText(TextPacketType type, String message) {
        TextPacketBody body;
        if (type == TextPacketType.POPUP) {
            MessageAndParams withParams = new MessageAndParams();
            withParams.setMessage(message);
            body = withParams;
        } else {
            MessageOnly only = new MessageOnly();
            only.setMessage(message);
            body = only;
        }
        TextPacket packet = new TextPacket();
        packet.setMessageType(type);
        packet.setBody(body);
        packet.setSendersXUID("");
        onLoop(() -> {
            if (joined) {
                client.sendImmediately(packet);
            }
        });
    }

    private void onLoop(Runnable task) {
        if (loop.inEventLoop()) {
            task.run();
        } else {
            loop.execute(task);
        }
    }

    @Override
    public String toString() {
        return getName();
    }
}
