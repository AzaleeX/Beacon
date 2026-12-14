package org.pnx.beacon.proxy.session;

import io.netty.channel.EventLoop;
import io.netty.util.concurrent.ScheduledFuture;
import org.cloudburstmc.netty.util.nethernet.TransportIdentityBinding;
import org.cloudburstmc.protocol.bedrock.data.PlayStatus;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.ClientToServerHandshakePacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayStatusPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.ServerToClientHandshakePacket;
import org.pnx.beacon.api.event.player.LoginEvent;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.auth.AuthException;
import org.pnx.beacon.proxy.auth.Crypto;
import org.pnx.beacon.proxy.auth.Identity;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.network.BedrockConnection;
import org.pnx.beacon.proxy.network.PacketHandler;
import org.pnx.beacon.proxy.maintenance.MaintenanceManager;
import org.pnx.beacon.proxy.network.ProtocolCodecs;
import org.pnx.beacon.proxy.security.Firewall;
import org.pnx.beacon.proxy.security.Moderation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.SecretKey;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/**
 * Handles a player's connection until it is handed to a {@link ProxiedPlayer}: protocol negotiation,
 * identity verification and the encryption handshake.
 */
public final class ClientLoginHandler implements PacketHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(ClientLoginHandler.class);

    private enum State {
        NETWORK_SETTINGS,
        LOGIN,
        AUTHENTICATING,
        ENCRYPTION,
        DONE
    }

    private record Encryption(SecretKey key, String handshakeJwt) {
    }

    private record Outcome(Identity identity, Encryption encryption, java.security.PublicKey identityKey) {
    }

    private final BeaconProxy proxy;
    private final BedrockConnection client;
    private final EventLoop loop;
    private final ScheduledFuture<?> timeout;
    private State state = State.NETWORK_SETTINGS;
    private ProtocolCodecs.Codecs codecs;
    private ProxiedPlayer player;
    private TransferTickets.Ticket ticket;

    public ClientLoginHandler(BeaconProxy proxy, BedrockConnection client) {
        this.proxy = proxy;
        this.client = client;
        this.loop = client.channel().eventLoop();
        BeaconConfig config = proxy.config();
        this.timeout = loop.schedule(() -> {
            if (player == null || !player.hasJoined()) {
                LOGGER.info("{} did not complete the login in time", player == null ? client.remoteAddress() : player.getName());
                if (player != null) {
                    player.disconnect(config.messages().get("login-timeout"));
                } else {
                    client.disconnect(config.messages().get("login-timeout"));
                }
            }
        }, config.network().loginTimeoutSeconds(), TimeUnit.SECONDS);
    }

    @Override
    public void handle(BedrockPacketWrapper wrapper) {
        BedrockPacket packet = wrapper.getPacket();
        switch (state) {
            case NETWORK_SETTINGS -> {
                if (packet instanceof RequestNetworkSettingsPacket request) {
                    onRequestNetworkSettings(request.getClientNetworkVersion());
                } else if (packet instanceof LoginPacket login) {
                    // Clients older than 1.19.30 log in without asking for network settings first.
                    rejectVersion(login.getClientNetworkVersion());
                } else {
                    client.close("Unexpected packet before login");
                }
            }
            case LOGIN -> {
                if (packet instanceof LoginPacket login) {
                    onLogin(login);
                } else {
                    client.close("Unexpected packet before login");
                }
            }
            case ENCRYPTION -> {
                if (packet instanceof ClientToServerHandshakePacket) {
                    state = State.DONE;
                    player.connectInitial(ticket);
                }
            }
            default -> {
                // AUTHENTICATING: the client waits for us; nothing to do with stray packets.
            }
        }
    }

    private void onRequestNetworkSettings(int protocol) {
        Optional<ProtocolCodecs.Codecs> negotiated = proxy.codecs().forProtocol(protocol);
        if (negotiated.isEmpty()) {
            rejectVersion(protocol);
            return;
        }
        codecs = negotiated.get();
        client.setCodecs(codecs.full(), codecs.playerInbound());

        NetworkSettingsPacket settings = new NetworkSettingsPacket();
        // Clients whose batches name their algorithm send small ones uncompressed, as Beacon does back.
        settings.setCompressionThreshold(codecs.full().getProtocolVersion() >= 649
                ? org.pnx.beacon.proxy.network.BedrockConnection.COMPRESSION_THRESHOLD : 1);
        settings.setCompressionAlgorithm(proxy.config().compression());
        client.sendImmediately(settings);
        client.setCompression(proxy.config().compression());
        state = State.LOGIN;
    }

    private void rejectVersion(int protocol) {
        boolean clientOutdated = proxy.codecs().isTooOld(protocol);
        LOGGER.info("{} uses unsupported protocol {} ({})", client.remoteAddress(), protocol,
                clientOutdated ? "too old" : "too new");
        PlayStatusPacket status = new PlayStatusPacket();
        status.setStatus(clientOutdated ? PlayStatus.LOGIN_FAILED_CLIENT_OLD : PlayStatus.LOGIN_FAILED_SERVER_OLD);
        client.sendImmediately(status);
        client.disconnect(proxy.config().messages().get(clientOutdated ? "outdated-client" : "outdated-server"));
    }

    private void onLogin(LoginPacket login) {
        BeaconConfig config = proxy.config();
        if (login.getClientNetworkVersion() != codecs.protocolVersion()) {
            client.close("Protocol changed during login");
            return;
        }
        if (proxy.isShuttingDown()) {
            client.disconnect(config.messages().get("shutdown"));
            return;
        }
        Optional<String> geo = proxy.shield().geoRefusal(client.remoteAddress().getAddress(), config.shield());
        if (geo.isPresent()) {
            REJECTIONS.info(LOGGER, "Refused {}: {}", client.remoteAddress(), geo.get());
            client.disconnect(config.messages().get(geo.get()));
            return;
        }
        Optional<Firewall.Ban> addressBan = proxy.firewall().findBan(client.remoteAddress().getAddress());
        if (addressBan.isPresent()) {
            REJECTIONS.info(LOGGER, "Refused {}: the address is banned ({})", client.remoteAddress(),
                    addressBan.get().reason());
            client.disconnect(Moderation.banMessage(config.messages(), addressBan.get()));
            return;
        }
        if (!proxy.limiter().tryLogin(client.remoteAddress().getAddress())) {
            proxy.firewall().recordViolation(client.remoteAddress().getAddress(), config.firewall());
            REJECTIONS.info(LOGGER, "{} is logging in too often", client.remoteAddress());
            client.disconnect("§cToo many login attempts. Wait a minute and try again.");
            return;
        }
        state = State.AUTHENTICATING;
        CompletableFuture.supplyAsync(() -> authenticate(login, config), proxy.blockingExecutor())
                .whenCompleteAsync(this::onAuthenticated, loop);
    }

    /** Runs off the network threads: may wait on Xbox Live, and the cryptography costs a few milliseconds. */
    private Outcome authenticate(LoginPacket login, BeaconConfig config) {
        // A login flood starts one virtual thread per attempt: bounding the cryptography keeps the CPU for
        // the players already in. The others wait their turn, and the login timeout still applies.
        try {
            AUTHENTICATIONS.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CompletionException(e);
        }
        try {
            if (client.isClosing()) {
                throw new CompletionException(new java.util.concurrent.CancellationException("client left"));
            }
            return verify(login, config);
        } finally {
            AUTHENTICATIONS.release();
        }
    }

    /** Rejected logins, limited so a login flood cannot fill the log. */
    private static final org.pnx.beacon.proxy.util.LogLimiter REJECTIONS = new org.pnx.beacon.proxy.util.LogLimiter(20);

    /** Logins verified at the same time, across all players. */
    private static final java.util.concurrent.Semaphore AUTHENTICATIONS =
            new java.util.concurrent.Semaphore(Math.max(4, Runtime.getRuntime().availableProcessors() * 2));

    private Outcome verify(LoginPacket login, BeaconConfig config) {
        try {
            Identity identity = proxy.authenticator().authenticate(login, config.onlineMode());
            java.security.PublicKey chainKey = Crypto.parsePublicKey(identity.identityPublicKey());
            Encryption encryption = null;
            // NetherNet is already encrypted by DTLS: its clients send everything after the login in the
            // clear and would never answer a ServerToClientHandshake.
            if (config.encryption() && client.isRakNet()) {
                KeyPair keyPair = Crypto.generateKeyPair();
                byte[] salt = Crypto.randomSalt();
                SecretKey key = Crypto.deriveKey(keyPair.getPrivate(), chainKey, salt);
                encryption = new Encryption(key, Crypto.createHandshakeJwt(keyPair, salt));
            }
            return new Outcome(identity, encryption, chainKey);
        } catch (AuthException | GeneralSecurityException e) {
            throw new CompletionException(e);
        }
    }

    private void onAuthenticated(Outcome outcome, Throwable error) {
        if (client.isClosing()) {
            return;
        }
        BeaconConfig config = proxy.config();
        if (error != null) {
            Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            if (cause instanceof AuthException auth && auth.kind() == AuthException.Kind.SERVICE_UNAVAILABLE) {
                LOGGER.warn("Cannot verify {}: {}", client.remoteAddress(), auth.getMessage());
            } else {
                REJECTIONS.info(LOGGER, "Rejected login from {}: {}", client.remoteAddress(), cause.getMessage());
                LOGGER.debug("Login rejection detail", cause);
            }
            client.disconnect(config.messages().get("auth-failed"));
            return;
        }

        Identity identity = outcome.identity();
        // On NetherNet the transport itself carries a validated identity; the login chain also says
        // whose it is. The two are the same only for the player that owns the connection, so a chain
        // replayed over someone else's DTLS link is rejected here (RakNet does this job through its
        // encryption handshake, and the transport reports no binding there).
        String transportMismatch = TransportIdentityBinding.mismatch(client.channel(), outcome.identityKey());
        if (transportMismatch != null) {
            LOGGER.warn("Rejected the login of {} from {}: {}", identity.name(), client.remoteAddress(),
                    transportMismatch);
            client.disconnect("§cSecurity check failed. Please reconnect.");
            return;
        }
        Optional<Firewall.Ban> ban = proxy.firewall().findBan(identity.name(), identity.authenticated() ? identity.xuid() : null);
        if (ban.isPresent()) {
            LOGGER.info("Refused {}: banned ({})", identity.name(), ban.get().reason());
            client.disconnect(Moderation.banMessage(config.messages(), ban.get()));
            return;
        }
        ProxiedPlayer newPlayer = new ProxiedPlayer(proxy, client, codecs, identity);
        if (!proxy.tickets().has(newPlayer.ticketKey()) && proxy.shield().antiBot().isUnderAttack() && !proxy.accounts().isKnown(newPlayer)
                && !newPlayer.hasPermission("beacon.antibot.bypass")) {
            LOGGER.info("Refused {}: new player during attack mode", identity.name());
            client.disconnect(config.messages().get("attack-mode"));
            return;
        }
        Optional<String> whitelisted = proxy.accounts().whitelistRefusal(newPlayer);
        if (whitelisted.isPresent()) {
            LOGGER.info("Refused {}: not on the whitelist", identity.name());
            client.disconnect(whitelisted.get());
            return;
        }
        if (proxy.maintenance().isNetwork() && !newPlayer.hasPermission(MaintenanceManager.BYPASS)) {
            LOGGER.info("Refused {}: the network is in maintenance", identity.name());
            client.disconnect(config.messages().get("maintenance"));
            return;
        }
        String ticketKey = newPlayer.ticketKey();
        boolean switching = proxy.tickets().has(ticketKey);
        if (!switching && !proxy.queue().mayJoinNetwork(newPlayer, proxy.getPlayerCount())) {
            client.disconnect(config.messages().get("proxy-full"));
            return;
        }
        proxy.findPlayer(identity).ifPresent(existing -> {
            if (existing.isSwitching()) {
                // The client is back before its previous connection timed out: expected when switching.
                LOGGER.debug("{} reconnected before the previous session closed", identity.name());
            } else {
                LOGGER.info("{} logged in again, closing the previous session", identity.name());
            }
            proxy.removePlayer(existing);
            existing.disconnect(config.messages().get("logged-in-elsewhere"));
        });

        this.ticket = proxy.tickets().take(ticketKey).orElse(null);
        this.player = newPlayer;
        proxy.addPlayer(newPlayer);
        if (ticket == null) {
            proxy.cluster().announceLogin(newPlayer);
        }
        LOGGER.info("{} [{}] logged in from {}{}", identity.name(),
                identity.authenticated() ? "xuid " + identity.xuid() : "offline",
                client.remoteAddress().getAddress().getHostAddress(),
                ticket != null ? " (switching to " + ticket.server() + ")" : "");

        proxy.getEventManager().fire(new LoginEvent(newPlayer, ticket != null)).thenAcceptAsync(event -> {
            if (client.isClosing()) {
                return;
            }
            if (event.isCancelled()) {
                LOGGER.info("{} was denied by a plugin: {}", identity.name(), event.getDenyReason());
                newPlayer.disconnect(event.getDenyReason());
                return;
            }
            Encryption encryption = outcome.encryption();
            if (encryption != null) {
                ServerToClientHandshakePacket handshake = new ServerToClientHandshakePacket();
                handshake.setHandshakeWebToken(encryption.handshakeJwt());
                client.sendImmediately(handshake);
                client.enableEncryption(encryption.key());
                state = State.ENCRYPTION;
            } else {
                state = State.DONE;
                newPlayer.connectInitial(ticket);
            }
        }, loop);
    }

    @Override
    public void onDisconnect(String reason) {
        timeout.cancel(false);
        if (player != null) {
            // Still logging in: the player session never got the connection, so it cleans up here.
            player.onDisconnect(reason);
        }
    }
}
