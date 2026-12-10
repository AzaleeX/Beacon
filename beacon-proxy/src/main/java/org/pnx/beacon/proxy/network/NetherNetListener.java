package org.pnx.beacon.proxy.network;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.EventLoopGroup;
import org.cloudburstmc.netty.channel.nethernet.config.NetherChannelOption;
import org.cloudburstmc.netty.channel.nethernet.NetherNetChannelFactory;
import org.cloudburstmc.netty.channel.nethernet.signaling.IceServerInfo;
import org.cloudburstmc.netty.channel.nethernet.signaling.JoinRefusal;
import org.cloudburstmc.netty.channel.nethernet.signaling.NetherNetHTTPServerSignaling;
import org.cloudburstmc.netty.channel.nethernet.signaling.PongData;
import org.cloudburstmc.netty.util.nethernet.NetherNetLogging;
import org.cloudburstmc.netty.util.nethernet.OperatorIdentity;
import org.cloudburstmc.netty.util.nethernet.TokenTrust;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.compat.BedrockCompat;
import org.jose4j.lang.JoseException;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.network.BedrockChannelSetup.ConnectionListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tel.schich.libdatachannel.PeerConnectionConfiguration;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.net.URI;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;

/**
 * The NetherNet (WebRTC) listener, alongside the RakNet one.
 * <p>
 * Signaling is HTTP on TCP on the same port number as the RakNet UDP listener, so players with a
 * recent client reach the network at one address; the port forward serves both transports at once.
 * Media (WebRTC over DTLS) needs its own UDP port because RakNet holds the UDP side of the listener
 * port: see {@code nethernet.webrtc-port}.
 * <p>
 * With {@code signaling-mode: nxs} or {@code hybrid}, an {@link NxsProvider} also registers the network
 * with an external signaling provider, which sends players straight to {@code webrtc-port}.
 * <p>
 * The server keeps its operator identity in {@code nethernet-identity.pem}, created on first start;
 * players pin its public key when their client asks if they trust the network, so the file must not
 * be deleted. Login chains that arrive over NetherNet are checked against the identity that opened
 * the transport (see {@link org.pnx.beacon.proxy.session.ClientLoginHandler}), and the MOTD mirrors
 * the RakNet advertisement, maintenance included.
 */
public final class NetherNetListener {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    /** Seconds a join may take to complete signaling, ICE and DTLS; the transport default suits LAN. */
    private static final int RTC_HANDSHAKE_TIMEOUT_SECONDS = 15;

    private final BeaconProxy proxy;
    private final EventLoopGroup group;
    private final ConnectionListener connectionListener;

    private OperatorIdentity identity;
    private Channel channel;
    private NxsProvider provider;
    private volatile boolean running;

    public NetherNetListener(BeaconProxy proxy, EventLoopGroup group, ConnectionListener connectionListener) {
        this.proxy = proxy;
        this.group = group;
        this.connectionListener = connectionListener;
    }

    /** Starts the listener; on any failure it logs and leaves RakNet to carry on. */
    public void start() {
        try {
            startUnchecked();
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private void startUnchecked() {
        BeaconConfig.NetherNet settings = proxy.config().netherNet();
        BeaconConfig.SignalingMode mode = settings.signalingMode();
        BeaconConfig.Listener listener = proxy.config().listener();

        NetherNetLogging.setNativeLogLevel("WARN");
        try {
            this.identity = OperatorIdentity.fromPemOrCreate(
                    proxy.getDataDirectory().resolve("nethernet-identity.pem").toFile(),
                    settings.identityDomain());
        } catch (GeneralSecurityException | IOException | JoseException e) {
            fail(e);
            return;
        }
        LOGGER.info("NetherNet identifies this network to players as '{}', with its identity key in {}",
                settings.identityDomain(), proxy.getDataDirectory().resolve("nethernet-identity.pem"));

        if (mode.nxs()) {
            NxsProvider nxs = new NxsProvider(proxy, group, connectionListener);
            try {
                nxs.start(listener.host(), settings.webrtcPort());
                this.provider = nxs;
                LOGGER.info("NetherNet registers with the NXS provider {}, with WebRTC media on udp/{}",
                        settings.nxs().endpoint(), settings.webrtcPort());
            } catch (Exception e) {
                nxs.close();
                if (mode == BeaconConfig.SignalingMode.NXS) {
                    fail(e);
                    return;
                }
                LOGGER.error("Could not register with the NXS provider ({}); players only arrive through "
                        + "built-in signaling", NxsProvider.failureMessage(e));
                LOGGER.debug("NXS startup failure", e);
            }
        }
        if (!mode.builtin()) {
            this.running = provider != null;
            return;
        }

        NetherNetHTTPServerSignaling.Builder builder = new NetherNetHTTPServerSignaling.Builder()
                .setIdentity(identity)
                // RakNet holds the UDP side of the listener port, so ICE runs on webrtc-port instead.
                .setIceOnLocalPort(false)
                .setTokenTrust(TokenTrust.MINECRAFT_AUTH)
                .setMaxConnectionsPerAddress(settings.maxConnectionsPerAddress())
                .setMaxPendingJoins(settings.maxPendingJoins())
                .setMotdProvider((host, remoteAddress, client) -> pong(host))
                // Refused here rather than at login, so the client goes back to the server list at once.
                .setPlayerFilter((host, player) -> proxy.isShuttingDown() ? JoinRefusal.ERROR : null);
        if (!settings.trustedProxies().isEmpty()) {
            builder.setForwardedForProxies(settings.trustedProxies());
        }
        List<String> advertised = advertisedAddresses(settings, listener.host());
        // STUN discovery and advertised addresses cannot both be set; a configured address makes
        // STUN unnecessary anyway.
        if (!advertised.isEmpty()) {
            builder.setAdvertisedAddresses(advertised);
        } else if (!settings.stunServers().isEmpty()) {
            builder.setStunServers(settings.stunServers());
        }
        if (settings.tls().certificate() != null) {
            Path directory = proxy.getDataDirectory();
            builder.setHttpsPem(directory.resolve(settings.tls().certificate()).toFile(),
                    directory.resolve(settings.tls().key()).toFile(),
                    settings.tls().password().isEmpty() ? null : settings.tls().password());
        }

        ServerBootstrap bootstrap = new ServerBootstrap()
                .group(group)
                .channelFactory(NetherNetChannelFactory.server(builder.build()))
                .option(NetherChannelOption.NETHER_SERVER_RTC_HANDSHAKE_TIMEOUT_SECONDS,
                        RTC_HANDSHAKE_TIMEOUT_SECONDS)
                // One UDP socket for the media of every peer, on the port the operator forwarded.
                // Without it ICE gathers on ephemeral ports, which no port forward covers.
                .option(NetherChannelOption.NETHER_SERVER_ICE_ADDRESS,
                        new InetSocketAddress(listener.host(), settings.webrtcPort()))
                .childHandler(new BedrockChannelSetup(true, "player/", BedrockCompat.CODEC, BedrockCompat.CODEC,
                        connectionListener));
        if (!settings.iceServers().isEmpty()) {
            List<URI> iceServers = new IceServerInfo.Builder().setUrls(settings.iceServers()).build().toUris();
            if (!iceServers.isEmpty()) {
                bootstrap.option(NetherChannelOption.NETHER_PEER_CONNECTION_CONFIG,
                        PeerConnectionConfiguration.DEFAULT.withIceServers(iceServers));
            }
        }

        InetSocketAddress address = new InetSocketAddress(listener.host(), settings.port());
        try {
            this.channel = bootstrap.bind(address).syncUninterruptibly().channel();
        } catch (RuntimeException e) {
            if (provider != null) {
                // Hybrid: the provider still brings players in.
                LOGGER.error("NetherNet signaling could not bind tcp/{}: {}. Players only arrive through NXS",
                        settings.port(), e.getMessage());
                this.running = true;
                return;
            }
            fail(e);
            return;
        }

        String scheme = settings.tls().certificate() == null ? "http" : "https and http";
        this.running = true;
        LOGGER.info("NetherNet signaling listening on tcp/{} over {}, with WebRTC media on udp/{}",
                settings.port(), scheme, settings.webrtcPort());
    }

    /**
     * The addresses put in the answers. WebRTC gathers a candidate on every interface it sees, container
     * and overlay networks included; each unreachable one costs the client a round of checks. A listener
     * bound to one address therefore announces only that one, unless STUN discovery runs (the transport
     * takes no list next to STUN servers) or addresses are configured.
     */
    static List<String> advertisedAddresses(BeaconConfig.NetherNet settings, String bindHost) {
        if (!settings.advertiseAddresses().isEmpty()) {
            return settings.advertiseAddresses();
        }
        if (!settings.stunServers().isEmpty() || bindHost == null || bindHost.isBlank()) {
            return List.of();
        }
        try {
            InetAddress bound = InetAddress.getByName(bindHost);
            return bound.isAnyLocalAddress() ? List.of() : List.of(bound.getHostAddress());
        } catch (UnknownHostException e) {
            return List.of();
        }
    }

    private void fail(Throwable cause) {
        String message = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        LOGGER.error("The NetherNet listener could not start: {}. Clients are not blocked: they fall back "
                + "to RakNet as long as it is reachable", message);
        LOGGER.debug("NetherNet startup failure", cause);
        close();
    }

    /** The server-list entry NetherNet clients read, with the same placeholders as the RakNet one. */
    private PongData pong(String advertisedHost) {
        BeaconConfig config = proxy.config();
        BeaconConfig.Listener listener = config.listener();
        BedrockCodec latest = proxy.codecs().latest();
        int online = proxy.networkPlayerCount();
        int max = Math.max(online, listener.maxPlayers());
        String motd = proxy.maintenance().isNetwork() ? config.maintenance().motd() : listener.motd();
        String subMotd = proxy.maintenance().isNetwork() ? config.maintenance().subMotd() : listener.subMotd();
        // Per-entry MOTD: a group (or forced host) can have its own in the "motds" section.
        if (!proxy.maintenance().isNetwork()) {
            String[] themed = proxy.motdFor(advertisedHost);
            if (themed != null) {
                motd = themed[0];
                subMotd = themed[1];
            }
        }
        motd = motd.replace("{online}", Integer.toString(online))
                .replace("{max}", Integer.toString(max))
                .replace("{version}", latest.getMinecraftVersion());
        subMotd = subMotd.replace("{online}", Integer.toString(online))
                .replace("{max}", Integer.toString(max))
                .replace("{version}", latest.getMinecraftVersion());
        return new PongData.Builder()
                .setServerName(motd)
                .setLevelName(subMotd)
                .setProtocol(latest.getProtocolVersion())
                .setVersion(latest.getMinecraftVersion())
                .setPlayerCount(online)
                .setMaxPlayerCount(max)
                .setGameType(0)
                // The proxy re-signs every chain in offline mode: tell the client, so it is ready
                // before it even connects.
                .setOnlineAuth(true)
                .setSelfSignedAuth(!config.onlineMode())
                .build();
    }

    public void stop() {
        running = false;
        close();
    }

    private void close() {
        NxsProvider nxs = this.provider;
        if (nxs != null) {
            nxs.close();
            this.provider = null;
        }
        // Closing the server channel is enough: NetherNetServerChannel.doClose stops the signaling
        // server it was bound with itself.
        Channel channel = this.channel;
        if (channel != null) {
            channel.close().awaitUninterruptibly(5_000);
            this.channel = null;
        }
    }

    public boolean isRunning() {
        return running;
    }

    /** The NXS registration, or null outside the nxs and hybrid modes or when it failed. */
    public NxsProvider provider() {
        return provider;
    }
}
