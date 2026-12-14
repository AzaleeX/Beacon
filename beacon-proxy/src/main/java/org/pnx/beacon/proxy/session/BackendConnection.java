package org.pnx.beacon.proxy.session;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.ScheduledFuture;
import org.cloudburstmc.netty.channel.nethernet.NetherNetChannelFactory;
import org.cloudburstmc.netty.channel.nethernet.config.NetherChannelOption;
import org.cloudburstmc.netty.channel.nethernet.signaling.NetherNetHTTPClientSignaling;
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.netty.util.nethernet.OperatorIdentity;
import org.cloudburstmc.protocol.bedrock.data.PlayStatus;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.ClientToServerHandshakePacket;
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayStatusPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.ServerToClientHandshakePacket;
import org.cloudburstmc.protocol.bedrock.packet.TransferPacket;
import org.pnx.beacon.api.server.ServerTransport;
import org.pnx.beacon.proxy.auth.Crypto;
import org.pnx.beacon.proxy.network.BedrockChannelSetup;
import org.pnx.beacon.proxy.network.BedrockConnection;
import org.pnx.beacon.proxy.network.NetworkTransport;
import org.pnx.beacon.proxy.network.PacketHandler;
import org.pnx.beacon.proxy.network.ProtocolCodecs;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.SecretKey;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The proxy's connection to a backend server on behalf of one player.
 * <p>
 * It logs in like a game client would (network settings, login, optional encryption) and completes
 * {@link #ready()} when the server answers {@code LOGIN_SUCCESS}. From that point everything is relayed
 * to the player unchanged, except kicks and transfers which the player session decides about.
 * <p>
 * The channel lives on the player's event loop, so relaying never crosses threads.
 */
public final class BackendConnection implements PacketHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(BackendConnection.class);

    /** Largest decompressed batch accepted from a backend; the library's 10 MiB is not always enough. */
    private static final int MAX_BATCH_BYTES = 128 * 1024 * 1024;

    private enum State {
        CONNECTING,
        NETWORK_SETTINGS,
        LOGIN,
        READY,
        CLOSED
    }

    /** Thrown through {@link #ready()} when the server could not be joined. */
    public static final class ConnectException extends Exception {
        public ConnectException(String message) {
            super(message, null, false, false);
        }
    }

    /** Callbacks into the player session, all on the event loop. */
    interface Listener {
        /** The server accepted the login; {@code loginSuccess} must be forwarded to the player. */
        void onBackendReady(BackendConnection backend, BedrockPacketWrapper loginSuccess);

        void onBackendPacket(BackendConnection backend, BedrockPacketWrapper wrapper);

        void onBackendReadComplete(BackendConnection backend);

        void onBackendTransfer(BackendConnection backend, BedrockPacketWrapper wrapper, TransferPacket transfer);

        /** The server kicked the player or the connection dropped after the login completed. */
        void onBackendLost(BackendConnection backend, String reason, boolean kicked);

        /** The connection to the server filled up or drained again. */
        default void onBackendWritability(BackendConnection backend, boolean writable) {
        }
    }

    private final BackendServerImpl server;
    private final ProtocolCodecs.Codecs codecs;
    /**
     * Signed off the event loop while the connection opens; sent once the server asks for it, then dropped:
     * it carries the player's skin (up to about a megabyte), and the connection lasts the whole stay.
     */
    private CompletableFuture<LoginPacket> login;
    private final PrivateKey loginKey;
    private final OperatorIdentity netherIdentity;
    private final EventLoop eventLoop;
    private final Listener listener;
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private BedrockConnection connection;
    private State state = State.CONNECTING;
    private ScheduledFuture<?> loginTimeout;

    private BackendConnection(BackendServerImpl server, ProtocolCodecs.Codecs codecs, CompletableFuture<LoginPacket> login,
                              PrivateKey loginKey, OperatorIdentity netherIdentity, EventLoop eventLoop,
                              Listener listener) {
        this.server = server;
        this.codecs = codecs;
        this.login = login;
        this.loginKey = loginKey;
        this.netherIdentity = netherIdentity;
        this.eventLoop = eventLoop;
        this.listener = listener;
    }

    /**
     * Connects to {@code server} on {@code eventLoop}. Must be called on that event loop.
     *
     * @param loginKey       private key of the identity in {@code login}, for the encryption handshake
     * @param netherIdentity what the connection presents when the server is reached over NetherNet: it must
     *                       carry the key {@code login} is signed with, as the server compares the two.
     *                       Unused (may be null) for RakNet servers
     */
    static BackendConnection open(BackendServerImpl server, ProtocolCodecs.Codecs codecs, CompletableFuture<LoginPacket> login,
                                  PrivateKey loginKey, OperatorIdentity netherIdentity, EventLoop eventLoop,
                                  NetworkTransport transport, int connectTimeoutMillis, Listener listener) {
        BackendConnection backend = new BackendConnection(server, codecs, login, loginKey, netherIdentity, eventLoop,
                listener);
        backend.connect(transport, connectTimeoutMillis);
        return backend;
    }

    private void connect(NetworkTransport transport, int connectTimeoutMillis) {
        InetSocketAddress address = server.getInfo().address();
        if (address.isUnresolved()) {
            address = new InetSocketAddress(address.getHostString(), address.getPort());
            if (address.isUnresolved()) {
                fail("cannot resolve " + address.getHostString());
                return;
            }
        }
        // Covers the whole login, not just the RakNet handshake: a server that accepts the connection but
        // never answers must not leave the player hanging.
        loginTimeout = eventLoop.schedule(() -> fail("login timed out"),
                connectTimeoutMillis * 2L, TimeUnit.MILLISECONDS);

        BedrockChannelSetup setup = new BedrockChannelSetup(false, "backend/" + server.getName() + "/", codecs.full(),
                codecs.backendInbound(), this::onChannelReady);
        Bootstrap bootstrap = new Bootstrap().group(eventLoop).handler(setup);
        if (server.getInfo().transport() == ServerTransport.NETHERNET) {
            if (netherIdentity == null) {
                fail("no NetherNet identity for this connection");
                return;
            }
            bootstrap.channelFactory(NetherNetChannelFactory.client(NetherNetHTTPClientSignaling::new))
                    .option(NetherChannelOption.NETHER_CLIENT_HANDSHAKE_TIMEOUT_MS, connectTimeoutMillis)
                    // One attempt: a server that is down shows up at once, and the fallback takes over.
                    .option(NetherChannelOption.NETHER_CLIENT_MAX_HANDSHAKE_ATTEMPTS, 1)
                    .option(NetherChannelOption.NETHER_CLIENT_IDENTITY, netherIdentity);
        } else {
            bootstrap.channelFactory(RakChannelFactory.client(transport.datagramChannel()))
                    .option(RakChannelOption.RAK_PROTOCOL_VERSION, codecs.raknetVersion())
                    .option(RakChannelOption.RAK_CONNECT_TIMEOUT, (long) connectTimeoutMillis)
                    .option(RakChannelOption.RAK_SESSION_TIMEOUT, 10_000L);
        }
        bootstrap.connect(address).addListener((ChannelFuture future) -> {
            if (!future.isSuccess()) {
                Throwable cause = future.cause();
                fail(cause == null ? "connection failed" : describe(cause));
                future.channel().close();
            } else if (state == State.CONNECTING) {
                state = State.NETWORK_SETTINGS;
                RequestNetworkSettingsPacket request = new RequestNetworkSettingsPacket();
                request.setClientNetworkVersion(codecs.protocolVersion());
                connection.sendImmediately(request);
            }
        });
    }

    private void onChannelReady(BedrockConnection connection) {
        this.connection = connection;
        connection.setMaxBatchBytes(MAX_BATCH_BYTES);
        connection.setHandler(this);
        if (state == State.CLOSED) {
            connection.close("Cancelled");
        }
    }

    public BackendServerImpl server() {
        return server;
    }

    /** Completes when the server accepted the login, fails with {@link ConnectException} otherwise. */
    public CompletableFuture<Void> ready() {
        return ready;
    }

    public boolean isReady() {
        return state == State.READY;
    }

    public void forward(BedrockPacketWrapper wrapper) {
        if (state == State.READY) {
            connection.forward(wrapper);
        }
    }

    public void flush() {
        if (state == State.READY) {
            connection.flush();
        }
    }

    public void send(BedrockPacket packet) {
        if (state == State.READY) {
            connection.sendImmediately(packet);
        }
    }

    public long ping() {
        return connection == null ? -1 : connection.ping();
    }

    /** Closes the connection; no callback fires for a close the session asked for. */
    public void close(String reason) {
        if (state == State.CLOSED) {
            return;
        }
        boolean wasReady = state == State.READY;
        state = State.CLOSED;
        cancelTimeout();
        if (!wasReady) {
            ready.completeExceptionally(new ConnectException(reason));
        }
        if (connection != null) {
            connection.close(reason);
        }
    }

    /** Sends the login now when it is signed already, else as soon as it is (on the event loop). */
    private void sendLogin() {
        CompletableFuture<LoginPacket> pending = login;
        login = null;
        if (pending == null) {
            return;
        }
        LoginPacket ready = pending.getNow(null);
        if (ready != null) {
            connection.sendImmediately(ready);
            return;
        }
        pending.whenCompleteAsync((packet, error) -> {
            if (state != State.LOGIN) {
                return; // closed or failed meanwhile
            }
            if (error != null) {
                LOGGER.warn("Cannot sign the login for {}", server.getName(), error);
                fail("cannot sign the login");
            } else {
                connection.sendImmediately(packet);
            }
        }, eventLoop);
    }

    @Override
    public void handle(BedrockPacketWrapper wrapper) throws GeneralSecurityException {
        BedrockPacket packet = wrapper.getPacket();
        switch (state) {
            case NETWORK_SETTINGS -> {
                if (packet instanceof NetworkSettingsPacket settings) {
                    connection.setCompression(settings.getCompressionAlgorithm());
                    state = State.LOGIN;
                    sendLogin();
                } else if (packet instanceof PlayStatusPacket status) {
                    fail("server refused the version: " + status.getStatus());
                } else if (packet instanceof DisconnectPacket disconnect) {
                    fail(disconnectMessage(disconnect));
                }
            }
            case LOGIN -> {
                if (packet instanceof ServerToClientHandshakePacket handshake) {
                    if (server.getInfo().transport() == ServerTransport.NETHERNET) {
                        // DTLS already encrypts NetherNet; following a Bedrock handshake on top would
                        // desynchronize the stream on the next packet.
                        LOGGER.warn("{} offered a Bedrock encryption handshake over NetherNet, ignoring it",
                                server.getName());
                        return;
                    }
                    Crypto.Handshake parsed = Crypto.readHandshakeJwt(handshake.getHandshakeWebToken());
                    SecretKey key = Crypto.deriveKey(loginKey, parsed.serverKey(), parsed.salt());
                    connection.enableEncryption(key);
                    connection.sendImmediately(new ClientToServerHandshakePacket());
                } else if (packet instanceof PlayStatusPacket status) {
                    if (status.getStatus() == PlayStatus.LOGIN_SUCCESS) {
                        state = State.READY;
                        cancelTimeout();
                        listener.onBackendReady(this, wrapper);
                        ready.complete(null);
                    } else {
                        fail(describe(status.getStatus()));
                    }
                } else if (packet instanceof DisconnectPacket disconnect) {
                    fail(disconnectMessage(disconnect));
                }
            }
            case READY -> {
                if (packet instanceof DisconnectPacket disconnect) {
                    state = State.CLOSED;
                    connection.close("Kicked");
                    listener.onBackendLost(this, disconnectMessage(disconnect), true);
                } else if (packet instanceof TransferPacket transfer) {
                    listener.onBackendTransfer(this, wrapper, transfer);
                } else {
                    listener.onBackendPacket(this, wrapper);
                }
            }
            default -> {
                // CONNECTING / CLOSED: nothing to do with late packets.
            }
        }
    }

    @Override
    public void onReadComplete() {
        if (state == State.READY) {
            listener.onBackendReadComplete(this);
        }
    }

    @Override
    public void onWritabilityChanged(boolean writable) {
        if (state == State.READY) {
            listener.onBackendWritability(this, writable);
        }
    }

    /** Stops or resumes reading what the server sends (backpressure toward a slow player). */
    void setReading(boolean reading) {
        if (connection != null) {
            connection.setReading(reading);
        }
    }

    @Override
    public void onDisconnect(String reason) {
        State previous = state;
        state = State.CLOSED;
        cancelTimeout();
        if (previous == State.READY) {
            listener.onBackendLost(this, "Lost connection to " + server.getName() + " (" + reason + ")", false);
        } else if (previous != State.CLOSED) {
            ready.completeExceptionally(new ConnectException(reason));
        }
    }

    private void fail(String reason) {
        if (state == State.CLOSED || state == State.READY) {
            return;
        }
        state = State.CLOSED;
        cancelTimeout();
        LOGGER.debug("Connection to {} failed: {}", server.getName(), reason);
        ready.completeExceptionally(new ConnectException(reason));
        if (connection != null) {
            connection.close(reason);
        }
    }

    private void cancelTimeout() {
        if (loginTimeout != null) {
            loginTimeout.cancel(false);
            loginTimeout = null;
        }
    }

    private static String disconnectMessage(DisconnectPacket disconnect) {
        String message = disconnect.getMessages() == null ? "" : disconnect.getMessages().getMessage();
        if (message == null || message.isBlank()) {
            return disconnect.getReason() == null ? "Disconnected" : disconnect.getReason().name();
        }
        return readable(message);
    }

    /**
     * Servers often kick with a client translation key ({@code disconnectionScreen.notAllowed}): the
     * client translates it on its disconnect screen, but the reason is also shown in chat and in logs,
     * where it would stay a raw key.
     */
    static String readable(String message) {
        String key = message.trim();
        if (key.startsWith("%")) {
            key = key.substring(1);
        }
        if (!key.startsWith("disconnectionScreen.") || key.contains(" ")) {
            return message;
        }
        String name = key.substring("disconnectionScreen.".length());
        return switch (name) {
            case "notAllowed" -> "you are not whitelisted on this server";
            case "serverFull" -> "the server is full";
            case "outdatedClient" -> "your game is too old for this server";
            case "outdatedServer" -> "this server does not support your game version yet";
            case "loggedinOtherLocation" -> "you logged in from another location";
            case "timeout" -> "the connection timed out";
            case "noReason", "kicked" -> "you were kicked";
            case "invalidSkin" -> "your skin is not allowed";
            case "invalidName" -> "your name is not allowed";
            case "notAuthenticated" -> "you must be signed in to Xbox Live";
            default -> name.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(java.util.Locale.ROOT);
        };
    }

    private static String describe(PlayStatus status) {
        return switch (status) {
            case LOGIN_FAILED_CLIENT_OLD -> "the server is newer than your game version";
            case LOGIN_FAILED_SERVER_OLD -> "the server does not support your game version yet";
            case LOGIN_FAILED_SERVER_FULL_SUB_CLIENT -> "the server is full";
            default -> "the server refused the login (" + status + ")";
        };
    }

    private static String describe(Throwable cause) {
        if (cause instanceof io.netty.channel.ConnectTimeoutException) {
            return "the server did not answer";
        }
        String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
    }
}
