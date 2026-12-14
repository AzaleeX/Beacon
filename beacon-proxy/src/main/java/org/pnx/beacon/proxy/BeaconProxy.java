package org.pnx.beacon.proxy;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.unix.UnixChannelOption;
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.protocol.bedrock.codec.compat.BedrockCompat;
import org.pnx.beacon.api.ProxyServer;
import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.api.event.EventManager;
import org.pnx.beacon.api.event.proxy.ProxyInitializeEvent;
import org.pnx.beacon.api.event.proxy.ProxyShutdownEvent;
import org.pnx.beacon.api.messaging.DataStore;
import org.pnx.beacon.api.messaging.Messenger;
import org.pnx.beacon.api.permission.PermissionProvider;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.plugin.PluginManager;
import org.pnx.beacon.api.scheduler.Scheduler;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.api.server.ServerInfo;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.api.server.ServerTransport;
import org.pnx.beacon.proxy.account.AccountManager;
import org.pnx.beacon.proxy.api.ApiServer;
import org.pnx.beacon.proxy.auth.Identity;
import org.pnx.beacon.proxy.cluster.ClusterManager;
import org.pnx.beacon.proxy.auth.LoginForger;
import org.pnx.beacon.proxy.auth.MojangAuthenticator;
import org.pnx.beacon.proxy.command.BuiltinCommands;
import org.pnx.beacon.proxy.command.CommandManagerImpl;
import org.pnx.beacon.proxy.command.ConsoleSource;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.config.ConfigException;
import org.pnx.beacon.proxy.config.ConfigLoader;
import org.pnx.beacon.proxy.console.ConsoleStyle;
import org.pnx.beacon.proxy.event.EventManagerImpl;
import org.pnx.beacon.proxy.network.BedrockChannelSetup;
import org.pnx.beacon.proxy.network.BedrockConnection;
import org.pnx.beacon.proxy.network.ConnectionLimiter;
import org.pnx.beacon.proxy.network.NetherNetListener;
import org.pnx.beacon.proxy.network.NetworkTransport;
import org.pnx.beacon.proxy.network.PacketHandler;
import org.pnx.beacon.proxy.network.PingAdvertiser;
import org.pnx.beacon.proxy.network.ProtocolCodecs;
import org.pnx.beacon.proxy.link.LinkServer;
import org.pnx.beacon.proxy.link.PairingManager;
import org.pnx.beacon.proxy.link.SharedDataStore;
import org.pnx.beacon.proxy.maintenance.MaintenanceManager;
import org.pnx.beacon.proxy.permission.ConfigPermissionProvider;
import org.pnx.beacon.proxy.queue.QueueManager;
import org.pnx.beacon.proxy.plugin.PluginLoader;
import org.pnx.beacon.proxy.scaling.ProcessLauncher;
import org.pnx.beacon.proxy.scaling.ScalingManager;
import org.pnx.beacon.proxy.scaling.ServerLauncher;
import org.pnx.beacon.proxy.scheduler.SchedulerImpl;
import org.pnx.beacon.proxy.chat.ChatManager;
import org.pnx.beacon.proxy.security.Firewall;
import org.pnx.beacon.proxy.security.NetworkShield;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.pnx.beacon.proxy.server.RejoinManager;
import org.pnx.beacon.proxy.server.ServerPinger;
import org.pnx.beacon.proxy.server.ServerRegistry;
import org.pnx.beacon.proxy.session.ClientLoginHandler;
import org.pnx.beacon.proxy.session.ProxiedPlayer;
import org.pnx.beacon.proxy.session.TransferTickets;
import org.pnx.beacon.proxy.store.SqlDatabase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The proxy: owns the configuration, the network listener, players and backend servers.
 */
public final class BeaconProxy implements ProxyServer {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final Duration ADVERTISEMENT_REFRESH = Duration.ofSeconds(2);
    private static final Duration HOUSEKEEPING = Duration.ofSeconds(30);
    private static final long PLAYER_DRAIN_MILLIS = 3000;
    private static final Duration TITLE_REFRESH = Duration.ofSeconds(2);
    /** How often players waiting for their server to come back are looked at. */
    private static final Duration REJOIN_CHECK = Duration.ofSeconds(3);
    private static final Duration DATA_SAVE = Duration.ofSeconds(5);
    private static final Duration QUEUE_TICK = Duration.ofSeconds(1);

    private final Path dataDirectory;
    private final long startedAt = System.currentTimeMillis();
    private final ExecutorService blockingExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final EventManagerImpl events = new EventManagerImpl(blockingExecutor);
    private final SchedulerImpl scheduler = new SchedulerImpl(blockingExecutor);
    private final CommandManagerImpl commands = new CommandManagerImpl(() -> config().messages().get("no-permission"));
    private final PluginLoader plugins = new PluginLoader(this, events, commands, scheduler);
    private final ServerRegistry servers = new ServerRegistry();
    private final ServerPinger pinger = new ServerPinger(blockingExecutor);
    private final TransferTickets tickets = new TransferTickets();
    private final MojangAuthenticator authenticator = new MojangAuthenticator();
    private final LoginForger forger = new LoginForger();
    private final ConsoleSource console = new ConsoleSource();
    private final Map<UUID, ProxiedPlayer> players = new ConcurrentHashMap<>();
    /** The same players by lower-case name, so commands, the API and the cluster find one without a scan. */
    private final Map<String, ProxiedPlayer> playersByName = new ConcurrentHashMap<>();
    /** Authenticated players by XUID: every login looks for an older session of the same person. */
    private final Map<String, ProxiedPlayer> playersByXuid = new ConcurrentHashMap<>();
    private final List<Channel> listeners = new ArrayList<>();
    private final AtomicBoolean shuttingDown = new AtomicBoolean();
    private final CountDownLatch stopped = new CountDownLatch(1);

    private volatile BeaconConfig config;
    private volatile PermissionProvider permissionProvider;
    private volatile boolean restartRequested;
    private DataDirectoryLock directoryLock;
    private ProtocolCodecs codecs;
    private NetworkTransport transport;
    private EventLoopGroup eventLoopGroup;
    /** Connections accepted and not yet in the game, against {@code security.max-pending-logins}. */
    private final java.util.concurrent.atomic.AtomicInteger pendingLogins = new java.util.concurrent.atomic.AtomicInteger();
    /** Run once the connection's login is over, joined or not: frees its place among the pending logins. */
    public static final io.netty.util.AttributeKey<Runnable> LOGIN_SLOT = io.netty.util.AttributeKey.valueOf("beacon-login-slot");
    private static final org.pnx.beacon.proxy.util.LogLimiter PENDING_REFUSALS = new org.pnx.beacon.proxy.util.LogLimiter(10);
    private final org.pnx.beacon.proxy.network.LoopWatchdog watchdog = new org.pnx.beacon.proxy.network.LoopWatchdog();
    private ConnectionLimiter limiter;
    private PingAdvertiser advertiser;
    private NetherNetListener netherNet;
    private final Firewall firewall;
    private final MaintenanceManager maintenance;
    private final SharedDataStore dataStore;
    private final PairingManager pairing;
    private final LinkServer link;
    private final QueueManager queue;
    private final RejoinManager rejoins;
    private final AccountManager accounts;
    private final ChatManager chat;
    private final NetworkShield shield;
    private final ClusterManager cluster;
    private ScalingManager scaling;
    private volatile ApiServer api;
    private SqlDatabase database = SqlDatabase.disabled();

    public BeaconProxy(Path dataDirectory) {
        this.dataDirectory = dataDirectory.toAbsolutePath();
        this.firewall = new Firewall(this.dataDirectory.resolve("firewall.json"));
        this.maintenance = new MaintenanceManager(this, this.dataDirectory.resolve("maintenance.json"));
        this.dataStore = new SharedDataStore(this.dataDirectory.resolve("datastore.json"));
        this.pairing = new PairingManager(this, this.dataDirectory.resolve("paired-servers.json"));
        this.link = new LinkServer(this, dataStore, pairing);
        this.queue = new QueueManager(this);
        this.rejoins = new RejoinManager(this);
        this.accounts = new AccountManager(this, this.dataDirectory);
        this.chat = new ChatManager(this, this.dataDirectory.resolve("chat.json"));
        this.shield = new NetworkShield(this.dataDirectory);
        this.cluster = new ClusterManager(this);
        this.scaling = new ScalingManager(this, new ProcessLauncher(this.dataDirectory));
    }

    /** Loads the config, plugins and opens the listener. Throws if the proxy cannot run. */
    public void start() throws ConfigException, IOException {
        // Before anything is read: a second proxy on this folder would overwrite this one's files.
        this.directoryLock = DataDirectoryLock.acquire(dataDirectory)
                .orElseThrow(() -> new DataDirectoryLock.HeldException(dataDirectory));
        this.config = ConfigLoader.load(dataDirectory.resolve("config.yml"));
        ConsoleStyle.apply(config.console());

        this.codecs = new ProtocolCodecs(config.network().acceptNewerProtocols());
        this.transport = NetworkTransport.select(config.network().nativeTransport());
        if (config.console().banner()) {
            ConsoleStyle.printBanner(getVersion(), "Bedrock " + codecs.latest().getMinecraftVersion() + " (protocol "
                    + codecs.latest().getProtocolVersion() + ") · Java " + Runtime.version().feature() + " · "
                    + transport.name() + " transport");
        }
        LOGGER.info("Starting Beacon {} on Java {}", getVersion(), Runtime.version());
        this.limiter = new ConnectionLimiter(config.security().maxConnectionsPerIp(), config.security().loginsPerMinute());
        this.advertiser = new PingAdvertiser(codecs.latest());
        this.permissionProvider = new ConfigPermissionProvider(() -> config().permissions());
        int threads = config.network().threads() > 0
                ? config.network().threads()
                : Math.max(2, Runtime.getRuntime().availableProcessors() * 2);
        this.eventLoopGroup = transport.newEventLoopGroup(threads, "beacon-network");
        watchdog.start(eventLoopGroup);

        if (config.onlineMode()) {
            authenticator.warmUp();
        } else {
            LOGGER.warn("online-mode is off: anyone can join with any name. Only use this behind another "
                    + "authenticating layer or for testing.");
        }
        if (config.forwarding().mode() == BeaconConfig.ForwardingMode.WATERDOG) {
            LOGGER.warn("Forwarding mode 'waterdog' is not signed: make sure your servers only accept "
                    + "connections from this proxy.");
        }
        servers.apply(config);
        pairing.load();
        this.database = SqlDatabase.open(config.database(), dataDirectory);
        firewall.attachDatabase(database);
        accounts.attachDatabase(database);
        firewall.load();
        maintenance.load();
        dataStore.load();
        accounts.load();
        chat.start();
        shield.load(config.shield(), blockingExecutor);
        BuiltinCommands.register(this, commands);
        commands.onlinePlayers(players::values);

        plugins.loadAll(dataDirectory.resolve("plugins"));
        plugins.enableAll();

        bind(threads);
        bindNetherNet();
        startBackgroundTasks();
        startLink();
        startCluster();
        startApi();
        events.fire(new ProxyInitializeEvent()).join();
        LOGGER.info("Beacon is listening on {}:{} (Bedrock {} / protocol {}, {} transport, {} threads) in {} ms",
                config.listener().host(), config.listener().port(), codecs.latest().getMinecraftVersion(),
                codecs.latest().getProtocolVersion(), transport.name(), threads,
                System.currentTimeMillis() - startedAt);
    }

    private void bind(int threads) {
        BeaconConfig.Listener listener = config.listener();
        InetSocketAddress address = new InetSocketAddress(listener.host(), listener.port());
        // With SO_REUSEPORT the kernel spreads players over one socket per thread; each player stays on
        // the same socket, so its RakNet session is never split.
        int sockets = transport.reusePort() ? threads : 1;
        for (int i = 0; i < sockets; i++) {
            ServerBootstrap bootstrap = new ServerBootstrap()
                    .channelFactory(RakChannelFactory.server(transport.datagramChannel(), datagram -> {
                        if (transport.reusePort()) {
                            datagram.config().setOption(UnixChannelOption.SO_REUSEPORT, true);
                        }
                    }))
                    .group(eventLoopGroup)
                    .option(RakChannelOption.RAK_ADVERTISEMENT, advertisement())
                    .option(RakChannelOption.RAK_SUPPORTED_PROTOCOLS, codecs.raknetVersions())
                    .option(RakChannelOption.RAK_PACKET_LIMIT, config.network().packetLimit())
                    .option(RakChannelOption.RAK_PROXY_PROTOCOL, config.network().proxyProtocol())
                    .childHandler(new BedrockChannelSetup(true, "player/", BedrockCompat.CODEC, BedrockCompat.CODEC,
                            this::onPlayerConnection));
            Channel channel = bootstrap.bind(address).syncUninterruptibly().channel();
            listeners.add(channel);
        }
    }

    /** The WebRTC listener next door; RakNet already holds the UDP side of its port. */
    private void bindNetherNet() {
        if (!config.netherNet().enabled()) {
            return;
        }
        this.netherNet = new NetherNetListener(this, eventLoopGroup, this::onPlayerConnection);
        netherNet.start();
    }

    private ByteBuf advertisement() {
        ByteBuf built = buildAdvertisement();
        if (built != null) {
            return built;
        }
        BeaconConfig.Listener listener = config.listener();
        return advertiser.forceBuild(motd(), subMotd(), networkPlayerCount(), listener.maxPlayers(), listener.port());
    }

    /** The server-list entry, or null when it did not change. */
    private ByteBuf buildAdvertisement() {
        BeaconConfig.Listener listener = config.listener();
        return advertiser.build(motd(), subMotd(), networkPlayerCount(), listener.maxPlayers(), listener.port());
    }

    private String motd() {
        return maintenance.isNetwork() ? config.maintenance().motd() : config.listener().motd();
    }

    /**
     * The server-list entry announced to a NetherNet player whose join names {@code advertisedHost}:
     * the per-group (or per-host) MOTD of the {@code motds} section when a matching host or forced
     * host exists, or null when the default one applies. RakNet pings carry no host.
     */
    public String[] motdFor(String advertisedHost) {
        BeaconConfig fresh = config;
        if (fresh == null || advertisedHost == null || advertisedHost.isBlank() || fresh.motds().isEmpty()) {
            return null;
        }
        String host = stripPort(advertisedHost.trim().toLowerCase(Locale.ROOT));
        if (host.isEmpty()) {
            return null;
        }
        String index = host;
        if (!fresh.motds().containsKey(host)) {
            String mapped = fresh.forcedHosts().entrySet().stream()
                    .filter(entry -> stripPort(entry.getKey().toLowerCase(Locale.ROOT)).equals(host))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null);
            if (mapped == null || !fresh.motds().containsKey(mapped.toLowerCase(Locale.ROOT))) {
                return null;
            }
            index = mapped.toLowerCase(Locale.ROOT);
        }
        BeaconConfig.Motd entry = fresh.motds().get(index);
        if (entry == null || (entry.motd().isEmpty() && entry.subMotd().isEmpty())) {
            return null;
        }
        return new String[]{entry.motd(), entry.subMotd()};
    }

    private static String stripPort(String host) {
        int colon = host.indexOf(':');
        return colon >= 0 ? host.substring(0, colon) : host;
    }

    private String subMotd() {
        return maintenance.isNetwork() ? config.maintenance().subMotd() : config.listener().subMotd();
    }

    private void startLink() {
        BeaconConfig.Link settings = config.link();
        if (!settings.enabled()) {
            return;
        }
        try {
            link.start(settings);
        } catch (RuntimeException e) {
            LOGGER.error("The Beacon link cannot listen on {}:{}: {}. Servers will not report their health.",
                    settings.host(), settings.port(), e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    /** Moves every player off {@code server} at once, as if each of them had lost the connection to it. */
    public void evacuate(BackendServerImpl server, String reason) {
        for (var player : List.copyOf(server.getPlayers())) {
            if (player instanceof ProxiedPlayer proxied) {
                proxied.evacuate(server, reason);
            }
        }
    }

    private void startCluster() {
        BeaconConfig.Cluster settings = config.cluster();
        if (!settings.enabled()) {
            return;
        }
        try {
            cluster.start(settings);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("The cluster cannot listen on {}:{}: {}. This proxy runs alone.", settings.host(),
                    settings.port(), e.getMessage());
        }
    }

    /** Players on the whole network: this proxy's, plus the cluster's when it is shared. */
    public int networkPlayerCount() {
        return cluster.isEnabled() && config.cluster().sharedPlayerCount() ? cluster.networkPlayerCount() : getPlayerCount();
    }

    private void startApi() {
        if (!config.api().enabled()) {
            return;
        }
        ApiServer server = new ApiServer(this, config.api());
        try {
            server.start();
            this.api = server;
        } catch (RuntimeException e) {
            // The proxy itself works without the API: report it and keep players coming in.
            LOGGER.error("The REST API cannot listen on {}:{}: {}", config.api().host(), config.api().port(),
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            server.stop();
        }
    }

    /** Sends an event to the API's WebSocket clients, when the API runs. */
    public void publish(String type, Map<String, ?> data) {
        ApiServer server = api;
        if (server != null) {
            server.publish(type, data);
        }
    }

    private void onPlayerConnection(BedrockConnection connection) {
        InetAddress ip = connection.remoteAddress().getAddress();
        if (shuttingDown.get()) {
            connection.setHandler(PacketHandler.NO_OP);
            connection.close("Shutting down");
            return;
        }
        if (config.firewall().whitelistMode() && !firewall.isAllowed(ip)) {
            LOGGER.debug("Refused {}: not on the allow list", ip.getHostAddress());
            connection.setHandler(PacketHandler.NO_OP);
            connection.close("Not allowed");
            return;
        }
        if (shield.onConnection(ip, config.shield()).isPresent()) {
            LOGGER.debug("Refused {}: on a blocklist", ip.getHostAddress());
            connection.setHandler(PacketHandler.NO_OP);
            connection.close("Blocklisted");
            return;
        }
        if (firewall.findBan(ip).filter(Firewall.Ban::automatic).isPresent()) {
            // Flooding addresses are dropped without a word; a ban set by a person is explained at login.
            connection.setHandler(PacketHandler.NO_OP);
            connection.close("Banned");
            return;
        }
        if (!limiter.tryOpen(ip)) {
            firewall.recordViolation(ip, config.firewall());
            PENDING_REFUSALS.info(LOGGER, "Refused a connection from {}: too many connections from this address",
                    ip.getHostAddress());
            connection.setHandler(PacketHandler.NO_OP);
            connection.close("Too many connections");
            return;
        }
        connection.channel().closeFuture().addListener(future -> limiter.close(ip));
        int maxPending = config.security().maxPendingLogins();
        if (maxPending > 0 && pendingLogins.get() >= maxPending) {
            PENDING_REFUSALS.info(LOGGER, "Refused a connection from {}: {} connections are already logging in",
                    ip.getHostAddress(), maxPending);
            connection.setHandler(PacketHandler.NO_OP);
            connection.close("Server busy");
            return;
        }
        pendingLogins.incrementAndGet();
        java.util.concurrent.atomic.AtomicBoolean held = new java.util.concurrent.atomic.AtomicBoolean(true);
        Runnable releaseSlot = () -> {
            if (held.getAndSet(false)) {
                pendingLogins.decrementAndGet();
            }
        };
        connection.channel().attr(LOGIN_SLOT).set(releaseSlot);
        connection.channel().closeFuture().addListener(future -> releaseSlot.run());
        connection.setHandler(new ClientLoginHandler(this, connection));
    }

    static void housekeep(String what, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            LOGGER.error("Cleaning up {} failed", what, e);
        }
    }

    private void startBackgroundTasks() {
        scheduler.repeat(null, () -> {
            ByteBuf advertisement = buildAdvertisement();
            if (advertisement != null) {
                advertiser.apply(listeners, advertisement);
                // The NXS provider lists the same entry: push it now rather than at the next heartbeat.
                NetherNetListener nether = netherNet;
                if (nether != null && nether.provider() != null) {
                    nether.provider().refreshStatus();
                }
            }
        }, ADVERTISEMENT_REFRESH, ADVERTISEMENT_REFRESH);
        scheduler.repeat(null, () -> {
            // Each on its own: one that fails must not leave the others' entries to pile up.
            housekeep("transfer tickets", tickets::cleanup);
            housekeep("login limits", limiter::cleanup);
            housekeep("firewall", () -> firewall.cleanup(config.firewall()));
            housekeep("pairing requests", pairing::cleanup);
        }, HOUSEKEEPING, HOUSEKEEPING);
        scheduler.repeat(null, dataStore::saveIfChanged, DATA_SAVE, DATA_SAVE);
        scheduler.repeat(null, accounts::saveIfChanged, DATA_SAVE, DATA_SAVE);
        scheduler.repeat(null, chat::tick, Duration.ofSeconds(1), Duration.ofSeconds(1));
        scheduler.repeat(null, queue::tick, QUEUE_TICK, QUEUE_TICK);
        Duration scalingCheck = Duration.ofSeconds(config.scaling().checkIntervalSeconds());
        scheduler.repeat(null, scaling::tick, scalingCheck, scalingCheck);
        Duration blocklistRefresh = Duration.ofHours(config.shield().blocklistRefreshHours());
        scheduler.repeat(null, () -> shield.refreshBlocklists(config.shield(), blockingExecutor), blocklistRefresh, blocklistRefresh);
        scheduler.repeat(null, () -> {
            String title = config.console().title();
            if (!title.isBlank()) {
                ConsoleStyle.setTitle(title(title));
            }
        }, Duration.ZERO, TITLE_REFRESH);
        scheduler.repeat(null, rejoins::tick, REJOIN_CHECK, REJOIN_CHECK);
        if (config.healthCheck().enabled()) {
            Duration interval = Duration.ofSeconds(config.healthCheck().intervalSeconds());
            scheduler.repeat(null, this::checkServers, Duration.ZERO, interval);
        }
    }

    /** Pings every server and logs servers going up or down. */
    /** Health checks in a row an online server must miss to be marked offline. */
    static final int MISSED_PINGS_BEFORE_OFFLINE = 2;

    /** Servers whose health check is still waiting for an answer. */
    private final Set<String> checking = ConcurrentHashMap.newKeySet();

    private void checkServers() {
        for (BackendServerImpl server : servers.all()) {
            checkServer(server);
        }
    }

    /**
     * Checks a server now rather than at the next interval: called when it links, since a server that links
     * has just started. Players waiting to go back to it (and queues) no longer wait out the interval.
     */
    public void checkServerSoon(BackendServerImpl server) {
        if (!config.healthCheck().enabled() || server.getStatus().state() == ServerStatus.State.ONLINE) {
            return;
        }
        checkServer(server);
        // The link may come up a moment before the game port opens: look once more shortly after.
        scheduler.runLater(null, () -> {
            if (server.getStatus().state() != ServerStatus.State.ONLINE) {
                checkServer(server);
            }
        }, Duration.ofSeconds(2));
    }

    private void checkServer(BackendServerImpl server) {
        Duration timeout = Duration.ofMillis(config.healthCheck().timeoutMillis());
        // One check at a time per server: with a timeout longer than the interval they piled up, and an
        // old answer arriving last overwrote a newer one.
        if (!checking.add(server.getName())) {
            return;
        }
        pinger.ping(server.getInfo(), timeout).whenComplete((status, error) -> checking.remove(server.getName()))
                .thenAccept(status -> {
            ServerStatus previous = server.getStatus();
            if (!server.applyCheck(status, MISSED_PINGS_BEFORE_OFFLINE)) {
                LOGGER.debug("Server {} missed a health check; still counted online", server.getName());
                return;
            }
            if (previous.state() != status.state()) {
                publish("server_status", Map.of("server", server.getName(),
                        "state", status.state().name().toLowerCase(), "latency", status.latencyMillis()));
                if (status.state() == ServerStatus.State.ONLINE) {
                    LOGGER.info("Server {} is online ({} ms)", server.getName(), status.latencyMillis());
                } else if (status.state() == ServerStatus.State.OFFLINE
                        && previous.state() == ServerStatus.State.UNKNOWN) {
                    // First check: usually a server not started yet or a wrong address, say where to look.
                    LOGGER.warn("Server {} is not answering on {} ({}). Start it, or fix servers.{}.address in "
                                    + "config.yml; Beacon keeps checking.", server.getName(),
                            server.getInfo().address(), server.getInfo().transport().configName(), server.getName());
                } else if (status.state() == ServerStatus.State.OFFLINE) {
                    LOGGER.warn("Server {} is not answering ({})", server.getName(), server.getInfo().address());
                }
                if (status.state() == ServerStatus.State.OFFLINE) {
                    suggestTransport(server, timeout);
                }
            }
        });
    }

    /**
     * A server that does not answer on its transport may be listening on the other one: recent
     * PowerNukkitX builds only speak NetherNet, for example. Asks once, and says which setting to change.
     */
    private void suggestTransport(BackendServerImpl server, Duration timeout) {
        ServerInfo info = server.getInfo();
        ServerTransport other = info.transport() == ServerTransport.RAKNET ? ServerTransport.NETHERNET : ServerTransport.RAKNET;
        if (other == ServerTransport.NETHERNET && !config.netherNet().enabled()) {
            // Without NetherNet there is no way to reach such a server; the advice would not help.
            return;
        }
        pinger.ping(new ServerInfo(info.name(), info.address(), info.restricted(), other), timeout).thenAccept(status -> {
            if (status.state() == ServerStatus.State.ONLINE && server.getStatus().state() != ServerStatus.State.ONLINE
                    && server.getInfo().transport() == info.transport()) {
                LOGGER.warn("Server {} answers over {} but not over {}: set servers.{}.transport to {} in "
                                + "config.yml (and reload)", server.getName(), other.configName(),
                        info.transport().configName(), server.getName(), other.configName());
            }
        });
    }

    /**
     * Re-reads config.yml. Servers, routing, forwarding, messages and permissions apply at once; listener,
     * network and security settings need a restart.
     */
    public void reload() throws ConfigException {
        BeaconConfig fresh = ConfigLoader.load(dataDirectory.resolve("config.yml"));
        servers.apply(fresh);
        this.config = fresh;
        ConsoleStyle.apply(fresh.console());
        LOGGER.info("Configuration reloaded");
    }

    @Override
    public void shutdown(String reason) {
        stop(reason, "shutdown", false);
    }

    /**
     * Stops the proxy so the launcher starts a fresh one in the same process: config.yml is read again in
     * full (listener and network included), plugins are loaded again from their jars.
     *
     * @throws ConfigException when config.yml is invalid; the proxy then keeps running untouched
     */
    public void restart(String reason) throws ConfigException {
        ConfigLoader.load(dataDirectory.resolve("config.yml"));
        stop(reason, "restarting", true);
    }

    /** Whether the proxy stopped to be started again. */
    public boolean isRestartRequested() {
        return restartRequested;
    }

    private void stop(String reason, String messageKey, boolean restart) {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        this.restartRequested = restart;
        LOGGER.info("{}: {}", restart ? "Restarting" : "Shutting down", reason);
        // Players are told first: closing a RakNet listener drops its connections on the spot, before any
        // disconnect message could leave. New connections are already refused by the shutdown flag.
        String message = config == null ? "Proxy stopped" : config.messages().get(messageKey);
        for (ProxiedPlayer player : players.values()) {
            player.disconnect(message);
        }
        long deadline = System.currentTimeMillis() + PLAYER_DRAIN_MILLIS;
        while (!players.isEmpty() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        try {
            for (Channel listener : listeners) {
                stopStep("listener", () -> listener.close().awaitUninterruptibly(5, TimeUnit.SECONDS));
            }
            stopStep("NetherNet", () -> {
                if (netherNet != null) {
                    netherNet.stop();
                }
            });
            // Plugins hear about the shutdown while the database, the link and the API still work.
            stopStep("shutdown event handlers", () -> {
                try {
                    events.fire(new ProxyShutdownEvent()).get(10, TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    LOGGER.warn("Shutdown event handlers did not finish within 10 seconds");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (java.util.concurrent.ExecutionException e) {
                    LOGGER.warn("A shutdown event handler failed", e.getCause());
                }
            });
            // Plugins next, while the database, the link and the shared data still work for their last saves;
            // then the scheduler, waiting for runs in progress, so no periodic save races the final ones below.
            stopStep("plugins", plugins::disableAll);
            stopStep("scheduler", scheduler::shutdown);
            stopStep("maintenance", maintenance::shutdown);
            stopStep("auto scaling", () -> {
                if (scaling != null) {
                    scaling.shutdown();
                }
            });
            stopStep("cluster", cluster::stop);
            stopStep("Beacon link", link::stop);
            stopStep("paired servers", link.pairing()::close);
            stopStep("shared data", dataStore::saveIfChanged);
            stopStep("accounts", accounts::saveIfChanged);
            stopStep("chat", chat::saveIfChanged);
            stopStep("firewall", firewall::close);
            stopStep("database", () -> {
                if (database != null) {
                    database.close();
                }
            });
            stopStep("API", () -> {
                ApiServer server = api;
                if (server != null) {
                    server.stop();
                }
            });
            stopStep("watchdog", watchdog::stop);
            stopStep("network threads", () -> {
                if (eventLoopGroup != null) {
                    eventLoopGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).awaitUninterruptibly(5, TimeUnit.SECONDS);
                }
            });
            stopStep("background tasks", blockingExecutor::shutdownNow);
            // Last: everything is saved, a restarted proxy may take the folder now.
            stopStep("data directory lock", () -> {
                if (directoryLock != null) {
                    directoryLock.close();
                }
            });
        } finally {
            // Whatever failed above, the launcher must not wait forever.
            LOGGER.info("Beacon stopped");
            stopped.countDown();
        }
    }

    /** One step of the shutdown: a failure is logged and the next steps still run. */
    private static void stopStep(String name, Runnable step) {
        try {
            step.run();
        } catch (Throwable t) {
            LOGGER.warn("Could not stop the {} cleanly", name, t);
        }
    }

    public void awaitShutdown() {
        try {
            stopped.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ players

    public void addPlayer(ProxiedPlayer player) {
        players.put(player.getUniqueId(), player);
        playersByName.put(nameKey(player.getName()), player);
        if (player.isAuthenticated() && !player.getXuid().isEmpty()) {
            playersByXuid.put(player.getXuid(), player);
        }
    }

    public void removePlayer(ProxiedPlayer player) {
        players.remove(player.getUniqueId(), player);
        if (player.isAuthenticated() && playersByXuid.remove(player.getXuid(), player)) {
            players.values().stream().filter(other -> other.isAuthenticated() && other.getXuid().equals(player.getXuid()))
                    .findFirst().ifPresent(other -> playersByXuid.putIfAbsent(player.getXuid(), other));
        }
        String key = nameKey(player.getName());
        if (playersByName.remove(key, player)) {
            // Two sessions of one name can overlap for a moment (a rejoin): keep pointing at the one left.
            players.values().stream().filter(other -> nameKey(other.getName()).equals(key)).findFirst()
                    .ifPresent(other -> playersByName.putIfAbsent(key, other));
        }
    }

    private static String nameKey(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /** A session of the same person: same UUID, same XUID, or the same name. */
    public Optional<ProxiedPlayer> findPlayer(Identity identity) {
        ProxiedPlayer byUuid = players.get(identity.uuid());
        if (byUuid != null) {
            return Optional.of(byUuid);
        }
        // Indexed: this runs for every login, and scanning every player made a login rush quadratic.
        if (identity.authenticated() && !identity.xuid().isEmpty()) {
            ProxiedPlayer byXuid = playersByXuid.get(identity.xuid());
            if (byXuid != null) {
                return Optional.of(byXuid);
            }
        }
        return Optional.ofNullable(playersByName.get(nameKey(identity.name())));
    }

    // ------------------------------------------------------------------ internals used by sessions

    public BeaconConfig config() {
        return config;
    }

    public ProtocolCodecs codecs() {
        return codecs;
    }

    public NetworkTransport transport() {
        return transport;
    }

    public MojangAuthenticator authenticator() {
        return authenticator;
    }

    public LoginForger forger() {
        return forger;
    }

    public ServerRegistry servers() {
        return servers;
    }

    public ServerPinger pinger() {
        return pinger;
    }

    public TransferTickets tickets() {
        return tickets;
    }

    public ConnectionLimiter limiter() {
        return limiter;
    }

    public Firewall firewall() {
        return firewall;
    }

    public MaintenanceManager maintenance() {
        return maintenance;
    }

    public LinkServer link() {
        return link;
    }

    public PairingManager pairing() {
        return pairing;
    }

    public NetherNetListener netherNet() {
        return netherNet;
    }

    public QueueManager queue() {
        return queue;
    }

    /** Connections accepted and still logging in. */
    public int pendingLogins() {
        return pendingLogins.get();
    }

    public org.pnx.beacon.proxy.network.LoopWatchdog watchdog() {
        return watchdog;
    }

    public RejoinManager rejoins() {
        return rejoins;
    }

    public ChatManager chat() {
        return chat;
    }

    public AccountManager accounts() {
        return accounts;
    }

    public NetworkShield shield() {
        return shield;
    }

    public ClusterManager cluster() {
        return cluster;
    }

    public ScalingManager scaling() {
        return scaling;
    }

    /** Replaces how auto scaling starts servers; call it before {@link #start()}. */
    public void setServerLauncher(ServerLauncher launcher) {
        this.scaling = new ScalingManager(this, launcher);
    }

    /** The shared data store itself, for the parts of the proxy that keep it in sync. */
    public SharedDataStore getSharedData() {
        return dataStore;
    }

    @Override
    public Messenger getMessenger() {
        return link;
    }

    @Override
    public DataStore getDataStore() {
        return dataStore;
    }

    /** Fills the console title template. */
    private String title(String template) {
        long online = servers.all().stream().filter(server -> server.getStatus().isAvailable()).count();
        Duration uptime = getUptime();
        return template.replace("{version}", getVersion())
                .replace("{online}", Integer.toString(networkPlayerCount()))
                .replace("{max}", Integer.toString(config.listener().maxPlayers()))
                .replace("{servers_online}", Long.toString(online))
                .replace("{servers}", Integer.toString(servers.all().size()))
                .replace("{uptime}", uptime.toHours() + "h" + uptime.toMinutesPart() + "m")
                .replace("{maintenance}", maintenance.isNetwork() ? " | MAINTENANCE" : "");
    }

    /** Executor for work that may block: authentication, plugin commands, event handlers. */
    public ExecutorService blockingExecutor() {
        return blockingExecutor;
    }

    public boolean isShuttingDown() {
        return shuttingDown.get();
    }

    public Duration getUptime() {
        return Duration.ofMillis(System.currentTimeMillis() - startedAt);
    }

    // ------------------------------------------------------------------ ProxyServer

    @Override
    public String getVersion() {
        String version = BeaconProxy.class.getPackage().getImplementationVersion();
        return version == null ? "dev" : version;
    }

    @Override
    public Collection<Player> getPlayers() {
        return List.copyOf(players.values());
    }

    @Override
    public int getPlayerCount() {
        return players.size();
    }

    @Override
    public Optional<Player> getPlayer(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(playersByName.get(nameKey(name)));
    }

    @Override
    public Optional<Player> getPlayer(UUID uniqueId) {
        return Optional.ofNullable(players.get(uniqueId));
    }

    @Override
    public Collection<BackendServer> getServers() {
        return List.copyOf(servers.all());
    }

    @Override
    public Optional<BackendServer> getServer(String name) {
        return servers.get(name).map(server -> server);
    }

    @Override
    public BackendServer registerServer(ServerInfo info) {
        return servers.register(info);
    }

    @Override
    public boolean unregisterServer(String name) {
        return servers.unregister(name);
    }

    @Override
    public EventManager getEventManager() {
        return events;
    }

    @Override
    public CommandManagerImpl getCommandManager() {
        return commands;
    }

    @Override
    public PluginManager getPluginManager() {
        return plugins;
    }

    @Override
    public Scheduler getScheduler() {
        return scheduler;
    }

    @Override
    public CommandSource getConsole() {
        return console;
    }

    @Override
    public PermissionProvider getPermissionProvider() {
        return permissionProvider;
    }

    @Override
    public void setPermissionProvider(PermissionProvider provider) {
        this.permissionProvider = Objects.requireNonNull(provider, "provider");
    }

    @Override
    public void broadcast(String message) {
        players.values().forEach(player -> player.sendMessage(message));
        console.sendMessage(message);
    }

    @Override
    public Path getDataDirectory() {
        return dataDirectory;
    }
}
