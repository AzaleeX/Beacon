package org.pnx.beacon.proxy.network;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.DecoderException;
import io.netty.util.ReferenceCountUtil;
import org.cloudburstmc.netty.channel.raknet.RakChannel;
import org.cloudburstmc.netty.channel.raknet.RakDisconnectReason;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.netty.handler.codec.raknet.common.RakSessionCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionStrategy;
import org.cloudburstmc.protocol.bedrock.netty.codec.encryption.BedrockEncryptionDecoder;
import org.cloudburstmc.protocol.bedrock.netty.codec.encryption.BedrockEncryptionEncoder;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec;
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockChannelInitializer;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket;
import org.cloudburstmc.protocol.common.util.VarInts;
import org.pnx.beacon.proxy.auth.Crypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.SecretKey;
import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * One Bedrock connection, to a player or to a backend server, sitting at the end of the Netty pipeline.
 * <p>
 * Unlike the protocol library's own session classes it never queues packets on a timer: what Beacon
 * relays is written as soon as it arrives and flushed once per read burst, so the proxy adds no latency
 * of its own. Every method must be called on the connection's event loop.
 */
public final class BedrockConnection extends ChannelInboundHandlerAdapter {

    public static final String NAME = "beacon-connection";
    private static final Logger LOGGER = LoggerFactory.getLogger(BedrockConnection.class);
    /**
     * Every packet in and out, one line each, at TRACE: turn it on in log4j2.xml with
     * {@code <Logger name="beacon.packets" level="TRACE"/>} to see what a client or server really sent.
     */
    private static final Logger PACKETS = LoggerFactory.getLogger("beacon.packets");
    /** How long a disconnected peer gets to read the disconnect message before the socket closes. */
    private static final long DISCONNECT_GRACE_MILLIS = 1500;
    /** Uncompressed size after which queued packets are flushed as a batch of their own. */
    private static final int MAX_BATCH_PAYLOAD = 2 * 1024 * 1024;
    /** Errors caused by peers, limited so a flood of bad connections cannot fill the log. */
    private static final org.pnx.beacon.proxy.util.LogLimiter ERRORS = new org.pnx.beacon.proxy.util.LogLimiter(20);
    private static final java.util.regex.Pattern FORMATTING = java.util.regex.Pattern.compile("§.?");

    private final Channel channel;
    private final String label;
    private PacketHandler handler = PacketHandler.NO_OP;
    private BedrockCodec codec;
    private BedrockCodecHelper helper;
    private String disconnectReason;
    private boolean closing;
    private boolean inactive;
    private int maxBatchBytes;
    private long pendingBytes;

    public BedrockConnection(Channel channel, String label, BedrockCodec initialCodec) {
        this.channel = channel;
        this.label = label;
        this.codec = initialCodec;
        this.helper = initialCodec.createHelper();
    }

    public Channel channel() {
        return channel;
    }

    public InetSocketAddress remoteAddress() {
        return (InetSocketAddress) channel.remoteAddress();
    }

    public boolean isActive() {
        return !inactive && channel.isActive();
    }

    /**
     * Whether this connection runs over RakNet. Over NetherNet DTLS already encrypts everything and the
     * client never takes part in the Bedrock encryption handshake.
     */
    public boolean isRakNet() {
        return channel instanceof RakChannel;
    }

    public boolean isClosing() {
        return closing || inactive;
    }

    public void setHandler(PacketHandler handler) {
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    public BedrockCodec codec() {
        return codec;
    }

    /** RakNet round-trip time in milliseconds, or -1 when unknown. */
    public long ping() {
        if (channel instanceof RakChannel rak) {
            RakSessionCodec session = rak.rakPipeline().get(RakSessionCodec.class);
            return session == null ? -1 : session.getPing();
        }
        return -1;
    }

    /**
     * Switches to the codecs of the negotiated protocol version.
     *
     * @param full    used to encode packets this connection sends
     * @param inbound used to decode what arrives
     */
    public void setCodecs(BedrockCodec full, BedrockCodec inbound) {
        channel.pipeline().get(BedrockPacketCodec.class).setCodec(inbound);
        this.codec = full;
        this.helper = full.createHelper();
        // Only writes go through this helper, and what is written is the proxy's own or a server's: a
        // server's command list or registry may be longer than the limits meant for untrusted input.
        this.helper.setEncodingSettings(EncodingSettings.UNLIMITED);
    }

    /** Batches smaller than this go out uncompressed (protocol 649 and later); also what clients are told. */
    public static final int COMPRESSION_THRESHOLD = 256;

    public void setCompression(PacketCompressionAlgorithm algorithm) {
        int rakVersion = channel instanceof RakChannel
                ? channel.config().getOption(RakChannelOption.RAK_PROTOCOL_VERSION)
                : BedrockChannelSetup.NETHERNET_RAK_VERSION;
        boolean prefixed = codec.getProtocolVersion() >= 649;
        CompressionStrategy strategy = BedrockChannelInitializer.getCompression(algorithm, rakVersion, false);
        if (maxBatchBytes > 0) {
            strategy = new LargeBatchCompression(strategy, rakVersion >= 10, maxBatchBytes);
        }
        if (prefixed) {
            strategy = new SmallBatchBypass(strategy, COMPRESSION_THRESHOLD);
        }
        channel.pipeline().replace(CompressionCodec.NAME, CompressionCodec.NAME, new CompressionCodec(strategy, prefixed));
    }

    /**
     * Raises the largest decompressed batch accepted from the peer, applied by the next
     * {@link #setCompression}. Only for trusted peers: the library default protects against decompression bombs.
     */
    public void setMaxBatchBytes(int maxBatchBytes) {
        this.maxBatchBytes = maxBatchBytes;
    }

    public void enableEncryption(SecretKey key) {
        if (channel.pipeline().get(BedrockEncryptionEncoder.NAME) != null) {
            throw new IllegalStateException("encryption is already enabled");
        }
        boolean ctr = codec.getProtocolVersion() >= 428;
        // Encryption handlers sit ahead of the compression codec on every transport; RakNet's FrameIdCodec
        // also is there, NetherNet has no framing handler at all.
        ChannelPipeline pipeline = channel.pipeline();
        pipeline.addBefore(CompressionCodec.NAME, BedrockEncryptionEncoder.NAME,
                new BedrockEncryptionEncoder(key, Crypto.createCipher(ctr, true, key)));
        pipeline.addBefore(CompressionCodec.NAME, BedrockEncryptionDecoder.NAME,
                new BedrockEncryptionDecoder(key, Crypto.createCipher(ctr, false, key)));
    }

    /** The helper packets are written with; set item definitions on it to send packets carrying items. */
    public BedrockCodecHelper helper() {
        return helper;
    }

    /** Queues a packet; it leaves with the next {@link #flush()}. */
    public void send(BedrockPacket packet) {
        if (!isClosing()) {
            queue(encode(packet));
        }
    }

    public void sendImmediately(BedrockPacket packet) {
        if (!isClosing()) {
            pendingBytes = 0;
            channel.writeAndFlush(traced(encode(packet)));
        }
    }

    /** Queues a packet received on another connection, without decoding or re-encoding it. */
    public void forward(BedrockPacketWrapper wrapper) {
        if (isClosing()) {
            return;
        }
        queue(BedrockPacketWrapper.create(wrapper.getPacketId(), wrapper.getSenderSubClientId(),
                wrapper.getTargetSubClientId(), null, wrapper.getPacketBuffer().retain()));
    }

    /**
     * Everything written until the next flush leaves as one batch. A burst relayed from a server can be
     * larger than what the receiving side accepts once decompressed (10 MiB for the protocol library), so
     * a batch is cut as soon as it grows past {@link #MAX_BATCH_PAYLOAD}.
     */
    private void queue(BedrockPacketWrapper wrapper) {
        if (PACKETS.isTraceEnabled()) {
            trace("->", wrapper.getPacketId(), wrapper.getPacketBuffer().readableBytes());
        }
        pendingBytes += wrapper.getPacketBuffer().readableBytes();
        channel.write(wrapper);
        if (pendingBytes >= MAX_BATCH_PAYLOAD) {
            flush();
        }
    }

    public void flush() {
        pendingBytes = 0;
        if (!inactive) {
            channel.flush();
        }
    }

    /**
     * Sends a disconnect screen and closes the connection shortly after, giving the peer time to read it.
     * Nothing received afterwards is handled.
     */
    public void disconnect(String reason) {
        if (isClosing()) {
            return;
        }
        DisconnectPacket packet = new DisconnectPacket();
        packet.getMessages().setMessage(plainText(reason));
        try {
            channel.writeAndFlush(traced(encode(packet)));
        } catch (RuntimeException e) {
            LOGGER.debug("[{}] cannot encode the disconnect packet", label, e);
        }
        this.closing = true;
        this.disconnectReason = reason;
        this.handler = new DrainingHandler(handler);
        channel.eventLoop().schedule(this::closeChannel, DISCONNECT_GRACE_MILLIS, TimeUnit.MILLISECONDS);
    }

    /** Closes the connection without telling the peer why. */
    public void close(String reason) {
        if (isClosing()) {
            return;
        }
        this.closing = true;
        this.disconnectReason = reason;
        channel.flush();
        closeChannel();
    }

    /**
     * A plain {@code close()} drops the RakNet session silently and the peer keeps the player until its
     * own timeout (a ghost player on the backend, "logged in from another location" on rejoin). Sending
     * the disconnection notification makes it leave at once; the forced close covers a peer that is gone.
     */
    private void closeChannel() {
        if (!channel.isOpen()) {
            return;
        }
        if (channel instanceof RakChannel rak) {
            RakSessionCodec session = rak.rakPipeline().get(RakSessionCodec.class);
            if (session != null) {
                session.disconnect();
                channel.eventLoop().schedule(() -> {
                    if (channel.isOpen()) {
                        channel.close();
                    }
                }, DISCONNECT_GRACE_MILLIS, TimeUnit.MILLISECONDS);
                return;
            }
        }
        channel.close();
    }

    private BedrockPacketWrapper encode(BedrockPacket packet) {
        int id = codec.getPacketDefinition(packet.getClass()).getId();
        ByteBuf buf = channel.alloc().ioBuffer(64);
        try {
            VarInts.writeUnsignedInt(buf, id & 0x3ff);
            codec.tryEncode(helper, buf, packet);
            return BedrockPacketWrapper.create(id, 0, 0, null, buf.retain());
        } catch (Exception e) {
            throw new IllegalStateException("Cannot encode " + packet.getClass().getSimpleName(), e);
        } finally {
            buf.release();
        }
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        try {
            if (msg instanceof BedrockPacketWrapper wrapper) {
                if (PACKETS.isTraceEnabled()) {
                    trace("<-", wrapper.getPacketId(), wrapper.getPacketBuffer().readableBytes());
                }
                handler.handle(wrapper);
            }
        } catch (Throwable t) {
            LOGGER.warn("[{}] error while handling a packet, closing the connection", label, t);
            close("Internal proxy error");
        } finally {
            ReferenceCountUtil.release(msg);
        }
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        try {
            handler.onReadComplete();
        } catch (Throwable t) {
            LOGGER.warn("[{}] error after reading packets", label, t);
        }
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) throws Exception {
        try {
            handler.onWritabilityChanged(channel.isWritable());
        } catch (Throwable t) {
            LOGGER.warn("[{}] error on a writability change", label, t);
        }
        super.channelWritabilityChanged(ctx);
    }

    /** Stops or resumes reading from the peer (backpressure); nothing happens once the connection closed. */
    public void setReading(boolean reading) {
        if (channel.isOpen() && channel.config().isAutoRead() != reading) {
            channel.config().setAutoRead(reading);
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        if (inactive) {
            return;
        }
        inactive = true;
        String reason = disconnectReason != null ? disconnectReason : "Connection closed";
        try {
            handler.onDisconnect(reason);
        } catch (Throwable t) {
            LOGGER.warn("[{}] error while handling the disconnect", label, t);
        }
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof RakDisconnectReason reason && disconnectReason == null) {
            disconnectReason = switch (reason) {
                case TIMED_OUT -> "Timed out";
                case CLOSED_BY_REMOTE_PEER, DISCONNECTED -> "Disconnected";
                case BAD_PACKET -> "Bad packet";
                case CONNECTION_REQUEST_FAILED -> "Connection refused";
                default -> reason.name().toLowerCase().replace('_', ' ');
            };
        }
        super.userEventTriggered(ctx, evt);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        if (isClosing()) {
            return;
        }
        if (cause instanceof DecoderException) {
            ERRORS.warn(LOGGER, "[{}] received an invalid packet, closing the connection: {}", label, rootMessage(cause));
        } else {
            ERRORS.warn(LOGGER, "[{}] network error, closing the connection: {}", label, rootMessage(cause));
        }
        LOGGER.debug("[{}] connection error", label, cause);
        close("Bad packet");
    }

    /**
     * The disconnect screen of recent clients (seen on 1.26.70) prints formatting codes as they are, "§cYou are
     * banned" instead of red text: it gets the message without them.
     */
    static String plainText(String message) {
        return message == null ? "" : FORMATTING.matcher(message).replaceAll("");
    }

    private BedrockPacketWrapper traced(BedrockPacketWrapper wrapper) {
        if (PACKETS.isTraceEnabled()) {
            trace("->", wrapper.getPacketId(), wrapper.getPacketBuffer().readableBytes());
        }
        return wrapper;
    }

    private void trace(String direction, int id, int bytes) {
        var definition = codec.getPacketDefinition(id);
        String name = definition == null ? "#" + id : definition.getFactory().get().getPacketType().name();
        PACKETS.trace("[{}] {} {} ({} bytes)", label, direction, name, bytes);
    }

    private static String rootMessage(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    @Override
    public String toString() {
        return label;
    }

    /** After a disconnect only the close notification still matters. */
    private record DrainingHandler(PacketHandler delegate) implements PacketHandler {

        @Override
        public void handle(BedrockPacketWrapper wrapper) {
        }

        @Override
        public void onDisconnect(String reason) {
            delegate.onDisconnect(reason);
        }
    }
}
