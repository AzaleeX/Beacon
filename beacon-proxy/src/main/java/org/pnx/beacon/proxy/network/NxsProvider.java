package org.pnx.beacon.proxy.network;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.EventLoopGroup;
import org.cloudburstmc.netty.signaling.ProviderClient;
import org.cloudburstmc.netty.signaling.ProviderDiagnostic;
import org.cloudburstmc.netty.signaling.ProviderStateStore;
import org.cloudburstmc.netty.signaling.ProviderTransport;
import org.cloudburstmc.netty.signaling.ServerStatus;
import org.cloudburstmc.netty.signaling.admission.AdmissionPrincipal;
import org.cloudburstmc.netty.signaling.provider.NativeProviderHostFactory;
import org.cloudburstmc.netty.signaling.provider.ProviderRuntimeConfiguration;
import org.cloudburstmc.netty.signaling.provider.ProviderShutdown;
import org.cloudburstmc.netty.util.nethernet.IpRangeSet;
import org.cloudburstmc.netty.util.nethernet.SecretValue;
import org.cloudburstmc.protocol.bedrock.codec.compat.BedrockCompat;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.network.BedrockChannelSetup.ConnectionListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Registration with an NXS (NetherNet external signaling) provider.
 * <p>
 * In the {@code nxs} and {@code hybrid} signaling modes, players do not have to reach Beacon's HTTP
 * signaling endpoint: they ask the provider, which knows this network from its registration, checks
 * them in, and sends them to {@code webrtc-port} with an admission ticket. The provider endpoint opened
 * here accepts only connections carrying such a ticket and hands them to the same login path as every
 * other player.
 * <p>
 * The registration lives in {@code nethernet/provider-state}: losing that folder makes the next start
 * register a brand new network at the provider.
 */
public final class NxsProvider implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    /** NetherNet's own files, next to config.yml. */
    static final String DATA_FOLDER = "nethernet";
    private static final String OPERATOR_LINK_FILE = "operator-link.txt";
    /** The provider refuses larger counts. */
    private static final int MAX_COUNT = 1_000_000;
    /** The provider refuses longer software versions. */
    private static final int MAX_VERSION_LENGTH = 128;

    private final BeaconProxy proxy;
    private final EventLoopGroup group;
    private final ConnectionListener connectionListener;
    private final AtomicLong droppedOutcomes = new AtomicLong();

    private volatile Channel channel;
    private volatile ProviderClient client;
    private volatile ProviderClient.Registration registration;
    private ProviderShutdown shutdown;

    public NxsProvider(BeaconProxy proxy, EventLoopGroup group, ConnectionListener connectionListener) {
        this.proxy = proxy;
        this.group = group;
        this.connectionListener = connectionListener;
    }

    /**
     * Opens the provider endpoint on {@code udpPort} and starts registering. Registration itself goes on
     * in the background: its outcome is logged.
     *
     * @param bindHost the address the listener binds
     * @param udpPort  the UDP port players are sent to, which must be forwarded like the listener port
     * @throws Exception when the endpoint cannot be opened or the settings are invalid
     */
    public void start(String bindHost, int udpPort) throws Exception {
        BeaconConfig.NetherNet settings = proxy.config().netherNet();
        Path folder = proxy.getDataDirectory().resolve(DATA_FOLDER);
        Files.createDirectories(folder);

        ProviderRuntimeConfiguration runtime = ProviderRuntimeConfiguration.resolve(
                runtimeSettings(settings, proxy.getDataDirectory(), proxy.codecs()), folder, bindHost, udpPort,
                bounded(proxy.config().listener().maxPlayers()));

        ProviderStateStore store = new ProviderStateStore(runtime.stateDirectory());
        ProviderTransport transport = null;
        try {
            ServerBootstrap bootstrap = new ServerBootstrap()
                    .group(group)
                    .childHandler(new BedrockChannelSetup(true, "player/", BedrockCompat.CODEC, BedrockCompat.CODEC,
                            connectionListener, this::outcomeObserver));
            NativeProviderHostFactory.Host host = NativeProviderHostFactory.open(bootstrap, runtime)
                    .toCompletableFuture().get(30, TimeUnit.SECONDS);
            this.channel = host.channel();
            transport = host.transport();
            host.warnings().forEach(warning -> LOGGER.warn("NXS: {}", warning));

            this.client = new ProviderClient(runtime.clientConfiguration(), store, transport, this::status,
                    this::health, NxsProvider::log);
            // The client owns the store and the transport from here on.
            store = null;
            transport = null;
            this.shutdown = new ProviderShutdown(client::stop, this::closeEndpoint, LOGGER::warn);
        } finally {
            if (transport != null) {
                transport.close();
            }
            if (store != null) {
                store.close();
            }
        }

        ProviderClient started = this.client;
        started.start().whenComplete((registered, failure) -> {
            if (failure != null) {
                LOGGER.error("NXS registration failed, no player will arrive through the provider: {}",
                        failureMessage(failure));
                LOGGER.debug("NXS registration failure", failure);
                close();
                return;
            }
            this.registration = registered;
            LOGGER.info(registered.publicAddress() != null
                    ? "Registered with the NXS provider (instance " + registered.instanceId()
                            + "). Players can join at " + registered.publicAddress()
                    : "Registered with the NXS provider (instance " + registered.instanceId()
                            + "); the addresses players join with are managed by the provider");
            started.operatorAction().thenAccept(this::announceOperatorAction);
        });
    }

    /** The provider settings, from config.yml. */
    static ProviderRuntimeConfiguration.Settings runtimeSettings(BeaconConfig.NetherNet settings, Path dataDirectory,
                                                                 ProtocolCodecs codecs) throws IOException {
        BeaconConfig.Nxs nxs = settings.nxs();
        ProviderClient.Location location;
        try {
            location = ProviderClient.Location.of(nxs.location());
        } catch (IllegalArgumentException invalid) {
            throw new IOException("nethernet.nxs.location needs a two-letter country code, a latitude and "
                    + "longitude pair, or both; city is optional");
        }
        String token;
        try {
            // "file:path" is read relative to Beacon's folder, like every other path in config.yml.
            token = SecretValue.resolve(nxs.token(), dataDirectory);
        } catch (IOException unreadable) {
            throw new IOException("nethernet.nxs.token: " + unreadable.getMessage(), unreadable);
        }
        return ProviderRuntimeConfiguration.Settings.builder(nxs.endpoint())
                .token(token == null ? "" : token)
                .advertiseAddresses(settings.advertiseAddresses())
                .assistedJoins(nxs.assistedJoins())
                .connectionChecks(nxs.connectionChecks())
                // The provider runs its own STUN; configured addresses already say where Beacon is.
                .stunDiscovery(settings.advertiseAddresses().isEmpty())
                .deregisterOnShutdown(nxs.deregisterOnShutdown())
                .location(location)
                .bedrockProtocols(bedrockProtocols(codecs))
                .gameOutcomes(true)
                .proxyProtocolRelays(IpRangeSet.empty())
                .build();
    }

    static ProviderClient.BedrockProtocols bedrockProtocols(ProtocolCodecs codecs) {
        return new ProviderClient.BedrockProtocols(codecs.protocolVersions(), codecs.latest().getMinecraftVersion());
    }

    /** Only channels the provider admitted carry a ticket; the others need no observer. */
    private GameOutcomeObserver outcomeObserver(Channel channel) {
        if (channel.attr(AdmissionPrincipal.KEY).get() == null) {
            return null;
        }
        return new GameOutcomeObserver(this::reportGameOutcome,
                protocol -> proxy.codecs().forProtocol(protocol).isPresent(), droppedOutcomes);
    }

    private boolean reportGameOutcome(String ticketId, ProviderClient.GameOutcome outcome, String reason) {
        ProviderClient current = this.client;
        return current != null && current.reportGameOutcome(ticketId, outcome, reason);
    }

    /** What the provider lists for this network: the same thing a RakNet ping shows. */
    private ServerStatus status() {
        BeaconConfig config = proxy.config();
        boolean maintenance = proxy.maintenance().isNetwork();
        String motd = maintenance ? config.maintenance().motd() : config.listener().motd();
        String subMotd = maintenance ? config.maintenance().subMotd() : config.listener().subMotd();
        int online = proxy.networkPlayerCount();
        int max = Math.max(online, config.listener().maxPlayers());
        String version = proxy.codecs().latest().getMinecraftVersion();
        return new ServerStatus(placeholders(motd, online, max, version), placeholders(subMotd, online, max, version),
                bounded(max), 0);
    }

    private static String placeholders(String text, int online, int max, String version) {
        return text.replace("{online}", Integer.toString(online))
                .replace("{max}", Integer.toString(max))
                .replace("{version}", version);
    }

    private ProviderClient.Health health() {
        String version = proxy.getVersion();
        if (version.length() > MAX_VERSION_LENGTH) {
            version = version.substring(0, MAX_VERSION_LENGTH);
        }
        int online = proxy.networkPlayerCount();
        int max = Math.max(online, proxy.config().listener().maxPlayers());
        // A shutting-down proxy keeps counting its players, but takes no new ones.
        boolean accepting = !proxy.isShuttingDown();
        return new ProviderClient.Health(accepting, bounded(max), new ProviderClient.Software("Beacon", version),
                new ProviderClient.ConnectedPlayers(bounded(online), System.currentTimeMillis()));
    }

    /** Pushes the status on the next heartbeat; an unchanged status sends nothing. */
    public void refreshStatus() {
        ProviderClient current = this.client;
        if (current != null) {
            current.requestStatusRefresh();
        }
    }

    private static void log(ProviderDiagnostic diagnostic) {
        String message = "NXS: " + diagnostic.message();
        switch (diagnostic.level()) {
            case DEBUG -> LOGGER.debug(message);
            case INFO -> LOGGER.info(message);
            case WARN -> LOGGER.warn(message);
        }
    }

    /**
     * The provider may hand the operator a link, such as one to claim this network in its dashboard.
     * It grants access, so it goes to a file only this user can read rather than to the console log.
     */
    private void announceOperatorAction(Optional<ProviderClient.OperatorAction> action) {
        Path file = proxy.getDataDirectory().resolve(DATA_FOLDER).resolve(OPERATOR_LINK_FILE);
        try {
            String message = storeOperatorAction(file, action);
            if (message != null) {
                LOGGER.info(message);
            }
        } catch (IOException e) {
            LOGGER.warn("Could not keep the NXS provider's link in {}: {}", file, e.getMessage());
        }
    }

    /** Writes the link to {@code file}, or removes the file when there is none. */
    static synchronized String storeOperatorAction(Path file, Optional<ProviderClient.OperatorAction> action)
            throws IOException {
        Files.deleteIfExists(file);
        if (action.isEmpty()) {
            return null;
        }
        ProviderClient.OperatorAction value = action.get();
        Files.createDirectories(file.getParent());
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        Files.writeString(file, value.text() + "\n" + value.url() + "\nExpires "
                + Instant.ofEpochMilli(value.expiresAt()) + "\n");
        return "NXS: " + value.text() + " The link is in " + file + ".";
    }

    /** The provider's own error text where it gave one, otherwise the exception type. */
    static String failureMessage(Throwable failure) {
        while (failure.getCause() != null && (failure instanceof java.util.concurrent.CompletionException
                || failure instanceof java.util.concurrent.ExecutionException)) {
            failure = failure.getCause();
        }
        if (failure instanceof ProviderClient.ProviderException) {
            return failure.getMessage();
        }
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    static int bounded(int count) {
        return Math.max(0, Math.min(count, MAX_COUNT));
    }

    /** The registration, or null before it completed or after it failed. */
    public ProviderClient.Registration registration() {
        return registration;
    }

    public boolean isRunning() {
        return client != null;
    }

    /** Game outcomes the provider did not take, for diagnostics. */
    public long droppedOutcomes() {
        return droppedOutcomes.get();
    }

    /** Where the endpoint is bound, or null. */
    public InetSocketAddress localAddress() {
        Channel current = this.channel;
        return current == null ? null : (InetSocketAddress) current.localAddress();
    }

    @Override
    public void close() {
        ProviderShutdown current = this.shutdown;
        this.shutdown = null;
        if (current != null) {
            // Drains at the provider first, then closes the endpoint through closeEndpoint.
            current.close();
            return;
        }
        closeEndpoint();
    }

    private void closeEndpoint() {
        Channel current = this.channel;
        this.channel = null;
        if (current != null) {
            current.close();
        }
        this.client = null;
        this.registration = null;
    }
}
