package org.pnx.beacon.proxy.network;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageCodec;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;

import java.util.List;

/**
 * The NetherNet counterpart of {@code FrameIdCodec}: a data channel message is one (compressed) batch,
 * without the 0xFE frame id RakNet puts in front. The compression and batch handlers above only take
 * {@link BedrockBatchWrapper}s, so the raw message is wrapped on the way in and unwrapped on the way out.
 */
@ChannelHandler.Sharable
public final class NetherNetBatchCodec extends MessageToMessageCodec<ByteBuf, BedrockBatchWrapper> {

    public static final String NAME = "nethernet-batch-codec";
    public static final NetherNetBatchCodec INSTANCE = new NetherNetBatchCodec();

    private NetherNetBatchCodec() {
    }

    @Override
    protected void encode(ChannelHandlerContext ctx, BedrockBatchWrapper batch, List<Object> out) {
        ByteBuf compressed = batch.getCompressed();
        if (compressed == null) {
            throw new IllegalStateException("Bedrock batch was not compressed");
        }
        out.add(compressed.retainedSlice());
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf message, List<Object> out) {
        if (message.isReadable()) {
            out.add(BedrockBatchWrapper.newInstance(message.readRetainedSlice(message.readableBytes()), null));
        }
    }
}
