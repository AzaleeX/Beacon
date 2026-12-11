package org.pnx.beacon.proxy.network;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import org.cloudburstmc.netty.channel.raknet.RakChannel;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.protocol.bedrock.PacketDirection;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.netty.codec.FrameIdCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.batch.BedrockBatchDecoder;
import org.cloudburstmc.protocol.bedrock.netty.codec.batch.BedrockBatchEncoder;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec_v3;
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockChannelInitializer;

import java.util.Objects;
import java.util.function.Function;

/**
 * Builds the Bedrock pipeline on a RakNet or NetherNet channel: frame id (RakNet only), (encryption,)
 * compression, batching, packet codec and finally the {@link BedrockConnection}.
 * <p>
 * On RakNet every batch is sent as one framed payload whose first byte is the Minecraft frame id 0xFE;
 * the codec here strips it and puts it back on the way out. NetherNet delivers the batch as the data
 * channel payload itself, so {@link NetherNetBatchCodec} only wraps and unwraps it.
 * <p>
 * NetherNet batching, compression and packet framing follow the same rules as RakNet protocol 11.
 */
public final class BedrockChannelSetup extends ChannelInitializer<Channel> {

    private static final int MINECRAFT_FRAME_ID = 0xFE;
    private static final FrameIdCodec FRAME_CODEC = new FrameIdCodec(MINECRAFT_FRAME_ID);
    private static final BedrockBatchDecoder BATCH_DECODER = new BedrockBatchDecoder();
    /** NetherNet uses this RakNet protocol version for framing and compression. */
    public static final int NETHERNET_RAK_VERSION = 11;

    @FunctionalInterface
    public interface ConnectionListener {
        /** Called on the channel's event loop once the pipeline is ready; must set a handler. */
        void onConnection(BedrockConnection connection);
    }

    private final PacketDirection direction;
    private final String labelPrefix;
    private final BedrockCodec fullCodec;
    private final BedrockCodec inboundCodec;
    private final ConnectionListener listener;
    private final Function<Channel, ChannelHandler> extraHandler;

    /**
     * @param towardsPlayers true for the listener players connect to, false for connections Beacon opens
     *                       to backend servers
     */
    public BedrockChannelSetup(boolean towardsPlayers, String labelPrefix, BedrockCodec fullCodec,
                               BedrockCodec inboundCodec, ConnectionListener listener) {
        this(towardsPlayers, labelPrefix, fullCodec, inboundCodec, listener, null);
    }

    /**
     * @param extraHandler builds, per channel, a handler placed between the packet codec and the
     *                     connection (it sees decoded packets both ways), or returns null for none
     */
    public BedrockChannelSetup(boolean towardsPlayers, String labelPrefix, BedrockCodec fullCodec,
                               BedrockCodec inboundCodec, ConnectionListener listener,
                               Function<Channel, ChannelHandler> extraHandler) {
        this.extraHandler = extraHandler;
        this.direction = towardsPlayers ? PacketDirection.CLIENT_BOUND : PacketDirection.SERVER_BOUND;
        this.labelPrefix = labelPrefix;
        this.fullCodec = Objects.requireNonNull(fullCodec);
        this.inboundCodec = Objects.requireNonNull(inboundCodec);
        this.listener = Objects.requireNonNull(listener);
    }

    @Override
    protected void initChannel(Channel channel) {
        channel.attr(PacketDirection.ATTRIBUTE).set(direction);
        boolean raknet = channel instanceof RakChannel;
        int rakVersion = raknet ? channel.config().getOption(RakChannelOption.RAK_PROTOCOL_VERSION)
                : NETHERNET_RAK_VERSION;

        BedrockPacketCodec packetCodec = new BedrockPacketCodec_v3(false);
        packetCodec.setCodec(inboundCodec);
        ChannelPipeline pipeline = channel.pipeline()
                .addLast(CompressionCodec.NAME, new CompressionCodec(
                        BedrockChannelInitializer.getCompression(PacketCompressionAlgorithm.ZLIB, rakVersion, true), false))
                .addLast(BedrockBatchDecoder.NAME, BATCH_DECODER)
                .addLast(BedrockBatchEncoder.NAME, new BedrockBatchEncoder())
                .addLast(BedrockPacketCodec.NAME, packetCodec);
        // Both put the transport's message into the BedrockBatchWrapper the compression codec takes.
        if (raknet) {
            pipeline.addBefore(CompressionCodec.NAME, FrameIdCodec.NAME, FRAME_CODEC);
        } else {
            pipeline.addBefore(CompressionCodec.NAME, NetherNetBatchCodec.NAME, NetherNetBatchCodec.INSTANCE);
        }

        if (extraHandler != null) {
            ChannelHandler extra = extraHandler.apply(channel);
            if (extra != null) {
                pipeline.addLast(extra);
            }
        }

        BedrockConnection connection = new BedrockConnection(channel, labelPrefix + channel.remoteAddress(), fullCodec);
        channel.pipeline().addLast(BedrockConnection.NAME, connection);
        listener.onConnection(connection);
    }
}
