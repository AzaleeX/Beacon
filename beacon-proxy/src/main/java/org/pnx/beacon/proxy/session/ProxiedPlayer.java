package org.pnx.beacon.proxy.session;

import io.netty.buffer.ByteBuf;
import io.netty.channel.EventLoop;
import io.netty.util.ReferenceCountUtil;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.TextPacketType;
import org.cloudburstmc.protocol.bedrock.data.payload.text.MessageAndParams;
import org.cloudburstmc.protocol.bedrock.data.payload.text.MessageOnly;
import org.cloudburstmc.protocol.bedrock.data.payload.text.AuthorAndMessage;
import org.cloudburstmc.protocol.bedrock.data.payload.text.TextPacketBody;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.data.PlayStatus;
import org.cloudburstmc.protocol.bedrock.data.PlayerActionType;
import org.cloudburstmc.protocol.bedrock.data.PlayerRespawnState;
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
import org.cloudburstmc.protocol.bedrock.packet.SubChunkRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayerActionPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemRegistryPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.RespawnPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackClientResponsePacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackStackPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePacksInfoPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetDifficultyPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetPlayerGameTypePacket;
import org.cloudburstmc.protocol.bedrock.packet.SetTimePacket;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.cloudburstmc.protocol.bedrock.packet.StopSoundPacket;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.protocol.bedrock.data.GameType;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.CommandRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetLocalPlayerAsInitializedPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkStackLatencyPacket;
import org.cloudburstmc.protocol.bedrock.packet.TransferPacket;
import org.pnx.beacon.api.command.Command;
import org.pnx.beacon.api.event.player.ChooseInitialServerEvent;
import org.pnx.beacon.api.event.player.DisconnectEvent;
import org.pnx.beacon.api.event.player.KickedFromServerEvent;
import org.pnx.beacon.api.event.player.PlayerChatEvent;
import org.pnx.beacon.api.event.player.PlayerCommandEvent;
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
import org.pnx.beacon.proxy.chat.ChatManager;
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
    /**
     * Latency of a connection RakNet does not measure (NetherNet), from Beacon's own
     * NetworkStackLatency probes: the id of the probe in flight, when it left, the last result.
     */
    private long probeId;
    private long probeSentNanos;
    private volatile long probedPing = -1;
    private java.util.concurrent.ScheduledFuture<?> probes;
    private static final long PROBE_INTERVAL_SECONDS = 5;
    /** Messages kept for a player still loading; a plugin sending more during a login does not use memory. */
    private static final int MAX_AFTER_SPAWN = 32;
    /** Messages for the player once they can see chat (welcome lines). */
    private final List<String> afterSpawn = new ArrayList<>();
    /** Waiting for a two-factor code: commands and chat stay on the proxy. */
    private volatile boolean locked;
    /** What the servers showed, for fast switching; null when fast switching is off. */
    private final WorldTracker tracker;
    private final PacketIdSet trackedPackets;
    /** Packets whose screen state a fast switch resets, by id; null when fast switching is off. */
    private final WorldTracker.Leftover[] leftoverIds;
    private final PacketIdSet swappablePackets;
    /** Ids of the packets looked at on every relayed packet, resolved once for the player's protocol. */
    private final int itemRegistryId;
    private final int availableCommandsId;
    private final int respawnPacketId;
    private final int levelChunkId;
    private final int textId;
    private final int latencyId;
    private final int chunkRadiusId;
    /** Ids looked at for every packet of a fast switch, resolved once. */
    private final int playerActionId;
    private final int loadingScreenId;
    private final int subChunkRequestId;
    private final int startGameId;
    private final int playStatusId;
    /** Stops reading the server while the player's connection is full, and the player while the server's is. */
    private final Backpressure towardClient;
    private final Backpressure towardServer;
    /** The once-per-connection registries the client already has, so a switch does not send them twice. */
    private final SessionRegistries registries;
    private final RelayDefinitions definitions = new RelayDefinitions();
    /** The player came through a transfer ticket: they switched servers, they did not join the network. */
    private boolean switchedIn;
    /** Server the player came from through a transfer ticket, "" when unknown. */
    private String switchedFrom = "";
    /** The last server the player was on, kept after leaving it (fallbacks, tickets). */
    private String lastServer = "";
    /** Link channel telling a server that a player leaving it is only switching servers. */
    public static final String SWITCH_CHANNEL = "beacon:switch";
    private static final long SWITCH_NOTICE_LEAD_MILLIS = 250;
    /** Longest command line passed on: the client allows far less, so longer ones are forged. */
    private static final int MAX_COMMAND_LENGTH = 1024;
    /** Registries already reported as differing between servers, to warn once each. */
    private final Set<Integer> reportedRegistries = new java.util.HashSet<>();
    /**
     * The current server showed the death screen and the player has not respawned yet. A dead client cannot
     * be fast switched: the new server has a living player and ignores its respawn, leaving it stuck.
     */
    private boolean dead;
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
        BedrockCodec full = codecs.full();
        this.trackedPackets = fast ? PacketIdSet.of(full, WorldTracker.TRACKED) : PacketIdSet.EMPTY;
        this.leftoverIds = fast ? WorldTracker.Leftover.byId(full) : null;
        this.swappablePackets = fast ? PacketIdSet.of(EntityIdSwap.affectedPackets(full)) : PacketIdSet.EMPTY;
        this.registries = new SessionRegistries(full);
        this.itemRegistryId = PacketIdSet.idOf(full, ItemRegistryPacket.class);
        this.availableCommandsId = PacketIdSet.idOf(full, AvailableCommandsPacket.class);
        this.respawnPacketId = PacketIdSet.idOf(full, RespawnPacket.class);
        this.levelChunkId = PacketIdSet.idOf(full, LevelChunkPacket.class);
        this.textId = PacketIdSet.idOf(full, TextPacket.class);
        this.latencyId = PacketIdSet.idOf(full, NetworkStackLatencyPacket.class);
        this.chunkRadiusId = PacketIdSet.idOf(full, RequestChunkRadiusPacket.class);
        this.playerActionId = PacketIdSet.idOf(full, PlayerActionPacket.class);
        this.loadingScreenId = PacketIdSet.idOf(full, ServerboundLoadingScreenPacket.class);
        this.subChunkRequestId = PacketIdSet.idOf(full, SubChunkRequestPacket.class);
        this.startGameId = PacketIdSet.idOf(full, StartGamePacket.class);
        this.playStatusId = PacketIdSet.idOf(full, PlayStatusPacket.class);
        this.towardClient = new Backpressure(loop, identity.name() + " (to the player)", () -> {
            BackendConnection current = backend;
            return current == null ? null : current::setReading;
        });
        this.towardServer = new Backpressure(loop, identity.name() + " (to the server)", () -> client::setReading);
    }

    /** Times a relay paused a side since startup (metrics). */
    public static long backpressurePauses() {
        return Backpressure.pauses();
    }

    @Override
    public void onWritabilityChanged(boolean writable) {
        towardClient.onWritabilityChanged(writable);
    }

    @Override
    public void onBackendWritability(BackendConnection connection, boolean writable) {
        if (connection == backend) {
            towardServer.onWritabilityChanged(writable);
        }
    }

    // ------------------------------------------------------------------ routing

    /** Starts the first connection: the ticket target when switching, otherwise forced host / try list. */
    void connectInitial(TransferTickets.Ticket ticket) {
        client.setHandler(this);
        BeaconConfig config = proxy.config();
        if (ticket != null) {
            switchedIn = true;
            switchedFrom = ticket.from() == null ? "" : ticket.from();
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
                // The future may complete on another thread: the player's state is only touched on its loop.
                loop.execute(() -> {
                    if (backend != connection) {
                        return; // Superseded, or the player left.
                    }
                    backend = null;
                    String reason = describe(error);
                    LOGGER.info("{} could not connect to {}: {}", getName(), chosen.getName(), reason);
                    attempt(candidates, reason);
                });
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
        towardServer.resume(); // The connection it waited for is being replaced.
        backend = BackendConnection.open(server, codecs, forgeLogin(config, switchedIn ? switchedFrom : null),
                proxy.forger().keyPair().getPrivate(), netherIdentityFor(server), loop, proxy.transport(),
                config.network().connectTimeoutMillis(), this);
        return backend;
    }

    /**
     * The login sent to a server, signed on a virtual thread while the connection to it opens: the client
     * data carries the skin, and signing it took up to 8 ms of the event loop every other player on it shares.
     */
    private CompletableFuture<LoginPacket> forgeLogin(BeaconConfig config, String fromServer) {
        int protocol = codecs.protocolVersion();
        return CompletableFuture.supplyAsync(
                () -> proxy.forger().forge(identity, protocol, address, config.forwarding(), fromServer),
                proxy.blockingExecutor());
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

    /** A link report younger than this proves the server is up: Beacon-PNX sends one every 2 seconds. */
    static final long FRESH_LINK_MILLIS = 5_000;

    /**
     * Checks the target answers before sending the player away, so nobody is sent to a dead server. A server
     * whose Beacon link reported in the last seconds is known to be up: the switch starts at once, without
     * the round trip of a ping (an HTTP probe for a NetherNet server).
     */
    private void switchWhenReachable(BackendServerImpl target, String notice, CompletableFuture<ConnectResult> result) {
        if (provenUp(target, proxy.link().isLinked(target), System.currentTimeMillis())) {
            decideSwitch(target, notice, ServerStatus.State.ONLINE, result);
            return;
        }
        BeaconConfig config = proxy.config();
        proxy.pinger().ping(target.getInfo(), Duration.ofMillis(config.healthCheck().timeoutMillis()))
                .thenAcceptAsync(status -> {
                    target.setStatus(status);
                    decideSwitch(target, notice, status.state(), result);
                }, loop);
    }

    /** Whether the server's own link vouches for it: linked, counted online, and heard from just now. */
    static boolean provenUp(BackendServerImpl target, boolean linked, long now) {
        return linked && target.getStatus().state() == ServerStatus.State.ONLINE
                && target.getHealth().filter(health -> now - health.updatedMillis() < FRESH_LINK_MILLIS).isPresent();
    }

    private void decideSwitch(BackendServerImpl target, String notice, ServerStatus.State state,
                              CompletableFuture<ConnectResult> result) {
        if (!connected) {
            result.complete(ConnectResult.of(ConnectResult.Status.PLAYER_DISCONNECTED));
        } else if (state != ServerStatus.State.ONLINE) {
            result.complete(new ConnectResult(ConnectResult.Status.SERVER_UNREACHABLE,
                    proxy.config().messages().get("server-unreachable", "server", target.getName())));
        } else if (switching || fastTransfer != null) {
            result.complete(ConnectResult.of(ConnectResult.Status.IN_PROGRESS));
        } else if (currentServer != null && currentServer.getName().equalsIgnoreCase(target.getName())) {
            // Checked again: a second request for the same server, waiting on its ping while the first one
            // switched, used to send the player to the server they were already on.
            result.complete(ConnectResult.of(ConnectResult.Status.ALREADY_CONNECTED));
        } else {
            switchTo(target, notice);
            result.complete(ConnectResult.of(ConnectResult.Status.SUCCESS));
        }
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
        } else if (tracker != null && dead) {
            LOGGER.info("{} reconnects to {}: dead players cannot be fast switched", getName(), target.getName());
        } else if (tracker != null && tracker.clientRuntimeId >= 0 && fastTransfer == null && backend != null && backend.isReady()) {
            LOGGER.info("{} is switching to {} (fast)", getName(), target.getName());
            // Told now, well before the old connection closes: a notice sent with the close loses the race.
            tellSwitchingAway(currentServer);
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
                System.currentTimeMillis() + config.transfer().ticketLifetimeSeconds() * 1000L,
                currentServer == null ? lastServer : currentServer.getName()));

        TransferPacket transfer = new TransferPacket();
        transfer.setServerAddress(reconnect.getHostString());
        transfer.setServerPort(reconnect.getPort());
        LOGGER.debug("{} is sent to {}:{} (joined through {})", getName(), reconnect.getHostString(),
                reconnect.getPort(), identity.serverAddress());
        client.sendImmediately(transfer);
        boolean told = tellSwitchingAway(currentServer);

        if (backend != null) {
            BackendConnection old = backend;
            backend = null;
            if (told) {
                // Lets the switch notice reach the server before it sees the player go.
                loop.schedule(() -> old.close("Switching servers"), SWITCH_NOTICE_LEAD_MILLIS, TimeUnit.MILLISECONDS);
            } else {
                old.close("Switching servers");
            }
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
        // NetherNet clients send the signaling URL they joined, e.g. "http://127.0.0.1:19132:19132":
        // a transfer to that would fail with "invalid IP address".
        int scheme = host.indexOf("://");
        if (scheme > 0) {
            host = host.substring(scheme + 3);
            int path = host.indexOf('/');
            if (path >= 0) {
                host = host.substring(0, path);
            }
            String[] parts = host.split(":", -1);
            if (!host.startsWith("[") && parts.length > 2 && java.util.Arrays.stream(parts).skip(1)
                    .allMatch(part -> !part.isEmpty() && part.chars().allMatch(Character::isDigit))) {
                host = parts[0] + ":" + parts[1];
            }
        }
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

    /**
     * Tells {@code server}, over the Beacon link, that the player about to leave it is only switching
     * servers, so it can keep quiet about it (Beacon-PNX: {@code hide-switch-messages}).
     */
    private boolean tellSwitchingAway(BackendServerImpl server) {
        return server != null && proxy.getMessenger().send(server, SWITCH_CHANNEL, identity.uuid().toString());
    }

    /** Takes the switch notice back: the switch was refused and the player stays on {@code server}. */
    private void tellStaying(BackendServerImpl server) {
        if (server != null) {
            proxy.getMessenger().send(server, SWITCH_CHANNEL, "-" + identity.uuid());
        }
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
        lastServer = server.getName();
        server.addPlayer(this);
        joined = true;
        Runnable loginSlot = client.channel().attr(org.pnx.beacon.proxy.BeaconProxy.LOGIN_SLOT).getAndSet(null);
        if (loginSlot != null) {
            loginSlot.run();
        }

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
        if (wrapper.getPacketId() == itemRegistryId
                && decode(wrapper) instanceof ItemRegistryPacket registry) {
            definitions.items(registry.getItemData());
            definitions.install(client.helper());
        }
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
        switch (registries.isRegistry(id) ? registries.check(id, body(wrapper)) : SessionRegistries.Verdict.FORWARD) {
            case DUPLICATE -> {
                return;
            }
            case CHANGED -> {
                if (reportedRegistries.add(id)) {
                    LOGGER.warn("{} sends {} different from the previous server's: players switching there without "
                                    + "reconnecting may see wrong items, trims or biomes. Give both servers the same "
                                    + "content, or use transfer.mode: reconnect", currentServer == null ? "A server"
                                    : currentServer.getName(),
                            codecs.full().getPacketDefinition(id) == null ? "packet " + id
                                    : codecs.full().getPacketDefinition(id).getFactory().get().getClass().getSimpleName());
                }
            }
            case FORWARD -> {
            }
        }
        if (tracker != null && id == levelChunkId) {
            // Servers of different versions send chunks differently: follow the one the client now gets.
            subChunkRequests = requestsSubChunks(wrapper);
            if (currentServer != null) {
                currentServer.setChunkMode(subChunkRequests);
            }
        }
        BedrockPacket decoded = null;
        boolean changed = false;
        if (id == respawnId()) {
            decoded = decode(wrapper);
            if (decoded instanceof RespawnPacket respawn) {
                // Searching: the death screen is up (or a join begins); ready: the player is back in the world.
                dead = respawn.getState() == PlayerRespawnState.SEARCHING_FOR_SPAWN;
                LOGGER.debug("{} respawn state {} from {}", getName(), respawn.getState(), currentServer);
            }
        }
        if (swap != null && swappablePackets.contains(id) && swap.mayContain(wrapper.getPacketBuffer())) {
            decoded = decode(wrapper);
            changed = decoded != null && swap.rewrite(decoded);
        }
        if (leftoverIds != null && id >= 0 && id < leftoverIds.length && leftoverIds[id] != null) {
            tracker.used(leftoverIds[id]);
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
            return codec.tryDecode(definitions.serverHelper(codec), buffer, wrapper.getPacketId(), PacketRecipient.CLIENT);
        } catch (Exception e) {
            LOGGER.debug("Cannot read packet {} for {}", wrapper.getPacketId(), getName(), e);
            return null;
        }
    }

    private int respawnId() {
        return respawnPacketId;
    }

    private int availableCommandsId() {
        return availableCommandsId;
    }

    /** The packet body, header excluded, without moving the wrapper's buffer. */
    private static ByteBuf body(BedrockPacketWrapper wrapper) {
        ByteBuf body = wrapper.getPacketBuffer().slice();
        body.skipBytes(Math.min(wrapper.getHeaderLength(), body.readableBytes()));
        return body;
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
            return (AvailableCommandsPacket) codec.tryDecode(definitions.serverHelper(codec), buffer, wrapper.getPacketId(),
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
        String host = transfer.getServerAddress();
        Optional<BackendServerImpl> target = findServer(host, port, null);
        if (target.isPresent()) {
            transferredTo(connection, target.get());
            return;
        }
        // A host name: resolving it may block, so not on the player's loop.
        BedrockPacketWrapper held = wrapper.retain();
        CompletableFuture.supplyAsync(() -> resolve(host), proxy.blockingExecutor()).whenCompleteAsync((resolved, error) -> {
            try {
                if (connection != backend || !connected) {
                    return;
                }
                Optional<BackendServerImpl> resolvedTarget = resolved == null ? Optional.empty() : findServer(host, port, resolved);
                if (resolvedTarget.isPresent()) {
                    transferredTo(connection, resolvedTarget.get());
                } else {
                    // Not a server of this network: the client leaves for it.
                    client.forward(held);
                    client.flush();
                }
            } finally {
                held.release();
            }
        }, loop);
    }

    private void transferredTo(BackendConnection connection, BackendServerImpl target) {
        LOGGER.info("{} was transferred by {} to {}", getName(), connection.server().getName(), target.getName());
        connect(target);
    }

    /** The server at {@code host:port}, by its configured host, its address, or {@code resolved} when given. */
    private Optional<BackendServerImpl> findServer(String host, int port, InetAddress resolved) {
        return proxy.servers().all().stream()
                .filter(server -> sameAddress(server.getInfo().address(), host, port, resolved))
                .findFirst();
    }

    static boolean sameAddress(InetSocketAddress server, String host, int port, InetAddress resolved) {
        if (server.getPort() != port || host == null) {
            return false;
        }
        if (server.getHostString().equalsIgnoreCase(host)) {
            return true;
        }
        InetAddress serverAddress = server.getAddress();
        if (serverAddress == null) {
            return false;
        }
        if (resolved != null) {
            return serverAddress.equals(resolved);
        }
        // An IP literal is compared without a lookup; a host name waits for its resolution.
        return host.equals(serverAddress.getHostAddress());
    }

    private static InetAddress resolve(String host) {
        try {
            return host == null ? null : InetAddress.getByName(host);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /** A readable reason from a failed connection future. */
    private static String describe(Throwable error) {
        Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null
                ? error.getCause() : error;
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }

    @Override
    public void onBackendLost(BackendConnection connection, String reason, boolean kicked) {
        FastTransfer fast = fastTransfer;
        if (fast != null && connection == fast.connection && connection != backend) {
            // The new server dropped the player before taking them over: they stay where they are.
            fast.refuse(reason);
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
        if (probeId != 0 && wrapper.getPacketId() == latencyId
                && decodeFromClient(wrapper) instanceof NetworkStackLatencyPacket answer
                && isProbeAnswer(answer.getCreationTime(), probeId)) {
            // The answer to Beacon's own probe: the server never asked for it.
            probedPing = Math.max(0, (System.nanoTime() - probeSentNanos) / 1_000_000);
            probeId = 0;
            return;
        }
        if (!locked && wrapper.getPacketId() == textId
                && handleChat(wrapper)) {
            return;
        }
        if (packet instanceof CommandRequestPacket request && !request.isInternal() && handleCommand(request.getCommand(), wrapper)) {
            return;
        }
        if (tracker != null && wrapper.getPacketId() == chunkRadiusId
                && decodeFromClient(wrapper) instanceof RequestChunkRadiusPacket radius) {
            chunkRadius = Math.max(2, Math.min(32, radius.getChunkRadius()));
        }
        forwardToBackend(wrapper);
        if (packet instanceof SetLocalPlayerAsInitializedPacket && !spawned) {
            spawned = true;
            if (pendingNotice != null) {
                sendMessage(pendingNotice);
                pendingNotice = null;
            }
            afterSpawn.forEach(this::sendMessage);
            afterSpawn.clear();
            if (client.ping() < 0 && probes == null) {
                probes = loop.scheduleAtFixedRate(this::probeLatency, 1, PROBE_INTERVAL_SECONDS, TimeUnit.SECONDS);
            }
        }
    }

    /**
     * Shows {@code message} as soon as the player is in a world: right away when they already are, else
     * when they spawn (a message sent during the login is lost).
     */
    public void sendWhenSpawned(String message) {
        onLoop(() -> {
            if (spawned) {
                sendMessage(message);
            } else if (afterSpawn.size() < MAX_AFTER_SPAWN) {
                afterSpawn.add(message);
            }
        });
    }

    /**
     * Runs Beacon's chat checks and the chat event on a chat message. True when this method took the
     * packet over: refused, or sent on (possibly changed) once the event was answered.
     */
    private boolean handleChat(BedrockPacketWrapper wrapper) {
        BedrockPacket decoded = wrapper.getPacket() instanceof TextPacket known ? known : decodeFromClient(wrapper);
        if (!(decoded instanceof TextPacket text) || text.getMessageType() != TextPacketType.CHAT
                || !(text.getBody() instanceof AuthorAndMessage body) || body.getMessage() == null) {
            return false;
        }
        String typed = body.getMessage();
        if (proxy.chat().inStaffMode(this)) {
            proxy.chat().staffChat(getName(), currentServer == null ? "-" : currentServer.getName(), false, typed);
            return true;
        }
        ChatManager.Verdict verdict = proxy.chat().chat(this, typed);
        if (!verdict.allowed()) {
            sendMessage(verdict.refusal());
            return true;
        }
        CompletableFuture<PlayerChatEvent> fired = proxy.getEventManager().fire(new PlayerChatEvent(this, verdict.message()));
        if (fired.isDone() && !fired.isCompletedExceptionally() && fired.join().getMessage().equals(typed)
                && !fired.join().isCancelled()) {
            return false; // Unchanged: the original packet goes on as is.
        }
        wrapper.retain();
        fired.whenCompleteAsync((event, error) -> {
            try {
                if (error != null || event.isCancelled() || !connected || event.getMessage().isEmpty()) {
                    return;
                }
                if (event.getMessage().equals(typed)) {
                    forwardToBackend(wrapper);
                    return;
                }
                body.setMessage(event.getMessage());
                text.setFilteredMessage("");
                if (backend != null && backend.isReady()) {
                    backend.send(text);
                }
            } finally {
                ReferenceCountUtil.safeRelease(wrapper);
            }
        }, loop);
        return true;
    }

    /**
     * Rate limits, mutes and the command event, then the proxy's own commands. True when the command does
     * not go to the server.
     */
    private boolean handleCommand(String line, BedrockPacketWrapper wrapper) {
        String trimmed = line.startsWith("/") ? line.substring(1).trim() : line.trim();
        if (trimmed.length() > MAX_COMMAND_LENGTH) {
            sendMessage("§cThis command is too long.");
            return true;
        }
        if (!proxy.chat().allowCommand(this)) {
            sendMessage(proxy.config().messages().get("commands-too-fast"));
            return true;
        }
        Optional<String> refusal = proxy.chat().refuseMutedCommand(this, trimmed);
        if (refusal.isPresent()) {
            sendMessage(refusal.get());
            return true;
        }
        boolean proxyCommand = isProxyCommand(trimmed);
        CompletableFuture<PlayerCommandEvent> fired = proxy.getEventManager()
                .fire(new PlayerCommandEvent(this, trimmed, proxyCommand));
        if (fired.isDone() && !fired.isCompletedExceptionally() && !fired.join().isCancelled()) {
            return proxyCommand && runProxyCommand(trimmed);
        }
        if (!proxyCommand) {
            // Asked to a plugin: the command waits for its answer, then goes to the server unless cancelled.
            wrapper.retain();
            fired.whenCompleteAsync((event, error) -> {
                try {
                    if (error == null && !event.isCancelled() && connected) {
                        forwardToBackend(wrapper);
                    }
                } finally {
                    ReferenceCountUtil.safeRelease(wrapper);
                }
            }, loop);
            return true;
        }
        fired.whenCompleteAsync((event, error) -> {
            if (error == null && !event.isCancelled() && connected) {
                runProxyCommand(trimmed);
            }
        }, loop);
        return true;
    }

    private boolean isProxyCommand(String trimmed) {
        if (trimmed.isEmpty()) {
            return false;
        }
        Optional<Command> command = proxy.getCommandManager().getCommand(trimmed.split(" ", 2)[0].toLowerCase(Locale.ROOT));
        return command.isPresent() && (command.get().permission() == null || hasPermission(command.get().permission()));
    }

    /** While locked, only /2fa goes through: other commands and chat never reach the server. */
    private boolean blockedWhileLocked(BedrockPacketWrapper wrapper) {
        if (wrapper.getPacket() instanceof CommandRequestPacket request) {
            String line = request.getCommand().startsWith("/") ? request.getCommand().substring(1) : request.getCommand();
            if (line.toLowerCase(Locale.ROOT).startsWith("2fa")) {
                return false;
            }
        } else if (wrapper.getPacketId() != textId) {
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
            return codec.tryDecode(definitions.helper(codec), buffer, wrapper.getPacketId(), PacketRecipient.SERVER);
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

        /** The new server's packets kept during the first dimension change, at most: past it the switch fails. */
        private static final int MAX_HELD_PACKETS = 8192;
        /** Radius of the empty chunks shown during a dimension change, as in WaterdogPE. */
        private static final int EMPTY_CHUNK_RADIUS = 3;
        /** How far from the spawn the client waits during the first dimension change. */
        private static final float AWAY = 2000;
        /** First protocol (1.21.20) whose client reports its loading screens. */
        private static final int LOADING_SCREEN_PROTOCOL = 712;
        /** How long a change waits for the client's loading screen to close once acknowledged. */
        private static final long LOADING_SCREEN_WAIT_SECONDS = 5;
        private static final long UNOPENED_SCREEN_WAIT_MILLIS = 1500;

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
        private boolean respawnAnswered;
        private int loadingScreens;
        /** The client reported opening a loading screen for the current change. */
        private boolean screenOpened;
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
                    forgeLogin(config, currentServer == null ? lastServer : currentServer.getName()),
                    proxy.forger().keyPair().getPrivate(), netherIdentityFor(target), loop, proxy.transport(),
                    config.network().connectTimeoutMillis(), ProxiedPlayer.this);
            this.timeout = loop.schedule(() -> fail("timed out"), config.transfer().fastTimeoutSeconds(), TimeUnit.SECONDS);
            connection.ready().whenComplete((ignored, error) -> {
                if (error != null) {
                    // Refused at login (full, whitelist, ban, down): the player stays on the old server.
                    loop.execute(() -> refuse(describe(error)));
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
            if (wrapper.getPacketId() == playerActionId
                    && decodeFromClient(wrapper) instanceof PlayerActionPacket action) {
                note("client action " + action.getAction());
                if (action.getAction() == PlayerActionType.CHANGE_DIMENSION_ACK) {
                    changeAcked = true;
                    advance();
                    return true;
                }
                if (action.getAction() == PlayerActionType.RESPAWN && !respawnAnswered) {
                    // Once only: a client that asks again is not satisfied by it, and answering every time
                    // makes the two ping-pong forever.
                    respawnAnswered = true;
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
            } else if (wrapper.getPacketId() == loadingScreenId
                    && decodeFromClient(wrapper) instanceof ServerboundLoadingScreenPacket screen) {
                note("client loading screen " + screen.getType());
                if (screen.getType() == ServerboundLoadingScreenPacketType.START_LOADING_SCREEN) {
                    screenOpened = true;
                }
                if (screen.getType() == ServerboundLoadingScreenPacketType.END_LOADING_SCREEN) {
                    screenClosed = true;
                    advance();
                }
                return ours;
            } else if (phase == Phase.FIRST_CHANGE
                    && wrapper.getPacketId() == subChunkRequestId
                    && decodeFromClient(wrapper) instanceof SubChunkRequestPacket request) {
                // The intermediate dimension is the proxy's: its sub-chunks are all air. A late request for the
                // old world is dropped: answering it would put air into the new world's chunks.
                if (request.getDimensionType().equals(tracker.dimension)) {
                    client.send(EmptyWorld.airSubChunks(request));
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
                // A client that opened its loading screen reports closing it: wait for that. One that
                // acknowledged without opening any (seen on 1.26.70) never will, and gets a short grace.
                boolean opened = screenOpened;
                long wait = opened ? LOADING_SCREEN_WAIT_SECONDS * 1000L : UNOPENED_SCREEN_WAIT_MILLIS;
                loop.schedule(() -> {
                    if (fastTransfer == this && changes == awaited && !screenClosed && !opened && screenOpened) {
                        advance(); // the screen opened late: give it the full wait
                    } else if (fastTransfer == this && changes == awaited && !screenClosed) {
                        note(screenOpened ? "loading screen still open, going on" : "no loading screen, going on");
                        screenClosed = true;
                        advance();
                    }
                }, wait, TimeUnit.MILLISECONDS);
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
                        if (wrapper.getPacketId() == startGameId) {
                            fail("cannot read the new server's StartGame");
                        }
                    }
                    default -> {
                    }
                }
                return true;
            }
            if (wrapper.getPacketId() == levelChunkId) {
                boolean requested = requestsSubChunks(wrapper);
                target.setChunkMode(requested);
                if (requested != oldChunkMode) {
                    fail("the new server sends its chunks " + (requested ? "in sub-chunk request mode" : "whole")
                            + ", unlike the old one; the client would keep the old world's chunks");
                    return true;
                }
            }
            boolean playerSpawn = wrapper.getPacketId() == playStatusId
                    && decode(wrapper) instanceof PlayStatusPacket status && status.getStatus() == PlayStatus.PLAYER_SPAWN;
            boolean hold = phase == Phase.FIRST_CHANGE;
            if (hold) {
                if (held.size() >= MAX_HELD_PACKETS) {
                    fail("the client took too long to change dimension (" + held.size() + " packets waiting)");
                    return true;
                }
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
            lastServer = target.getName();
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

            DimensionType current = tracker.dimension == null ? EmptyWorld.OVERWORLD : tracker.dimension;
            DimensionType first = !current.equals(targetDimension) ? targetDimension
                    : current.equals(EmptyWorld.OVERWORLD) ? EmptyWorld.NETHER : EmptyWorld.OVERWORLD;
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
            screenOpened = false;
            ChangeDimensionPacket change = new ChangeDimensionPacket();
            change.setDimension(dimension);
            change.setPosition(position);
            // Not a respawn: with it set the client goes on to respawn the player and waits for the server to
            // finish that, which a living player's server never does. PowerNukkitX and Spectrum leave it off.
            change.setRespawn(false);
            // Without an id the client never reports its loading screen closing, and each change then waits
            // for the full timeout: a fast switch took over ten seconds.
            change.setLoadingScreenId(++loadingScreens);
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
                        client.send(EmptyWorld.emptyChunkPacket(centerX + x, centerZ + z, dimension, subChunkRequests));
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

        /**
         * The new server refused the player before taking them over (kicked at login, unreachable): they
         * keep playing where they are, told why. Reconnecting would send them to a server that refuses them
         * and, when the first server was the only one, off the network.
         */
        void refuse(String reason) {
            if (fastTransfer != this) {
                return;
            }
            if (backend == connection) {
                fail(reason); // Already taken over: nothing to go back to.
                return;
            }
            fastTransfer = null;
            timeout.cancel(false);
            releaseHeld();
            connection.close("Switch refused");
            tellStaying(currentServer);
            LOGGER.info("{} could not switch to {} ({}); staying on {}", getName(), target.getName(), reason,
                    currentServer == null ? "the current server" : currentServer.getName());
            if (connected) {
                sendMessage(proxy.config().messages().get("kicked", "server", target.getName(), "reason", reason));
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

    /** Whether a relayed chunk asks for its sub-chunks; see {@link EmptyWorld#requestsSubChunks(ByteBuf)}. */
    private boolean requestsSubChunks(BedrockPacketWrapper wrapper) {
        ByteBuf buffer = wrapper.getPacketBuffer().duplicate();
        try {
            buffer.skipBytes(wrapper.getHeaderLength());
            return EmptyWorld.requestsSubChunks(buffer);
        } catch (RuntimeException e) {
            return subChunkRequests;
        }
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
        if (proxy.config().chat().logCommands()) {
            LOGGER.info("{} ran /{}", getName(), trimmed);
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
        towardClient.resume();
        towardServer.resume();
        if (probes != null) {
            probes.cancel(false);
        }
        if (fastTransfer != null) {
            fastTransfer.abandon(); // Closes the new server's connection and frees the packets it held.
        }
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
        long rak = client.ping();
        return rak >= 0 ? rak : probedPing;
    }

    /** Clients echo the timestamp scaled (x1000 or x1000000 depending on the version). */
    static boolean isProbeAnswer(long echoed, long probe) {
        return echoed == probe || echoed == probe * 1000 || echoed == probe * 1_000_000;
    }

    /** Sends a NetworkStackLatency probe the client answers at once; runs on the player's loop. */
    private void probeLatency() {
        if (!connected) {
            return;
        }
        if (probeId != 0 && System.nanoTime() - probeSentNanos > TimeUnit.SECONDS.toNanos(PROBE_INTERVAL_SECONDS * 2)) {
            probedPing = -1; // Unanswered: not measurable on this client.
        }
        // Far from the server's own probes (milliseconds since the epoch, or small counters).
        probeId = java.util.concurrent.ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_000_000_000L);
        probeSentNanos = System.nanoTime();
        NetworkStackLatencyPacket probe = new NetworkStackLatencyPacket();
        probe.setCreationTime(probeId);
        probe.setFromServer(true);
        client.sendImmediately(probe);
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
