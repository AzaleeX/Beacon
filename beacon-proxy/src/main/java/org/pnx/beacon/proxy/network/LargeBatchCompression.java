package org.pnx.beacon.proxy.network;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import org.cloudburstmc.protocol.bedrock.data.CompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.BatchCompression;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionStrategy;
import org.cloudburstmc.protocol.common.util.Zlib;

/**
 * Lifts the protocol library's fixed 10 MiB cap on a decompressed batch, for connections to backend
 * servers only.
 * <p>
 * A server may legitimately send more than that in one batch (many chunks or entities at once, big
 * command or item tables); the library would then drop the connection with "Inflated data exceeds
 * maximum size". Backends are trusted, so their batches get a higher cap. Player connections keep the
 * library's cap, which protects the proxy from decompression bombs.
 */
final class LargeBatchCompression implements CompressionStrategy {

    private final CompressionStrategy delegate;
    private final BatchCompression zlib;

    /**
     * @param delegate the library's strategy for the connection, used for everything but zlib inflation
     * @param raw      whether zlib batches carry no header (RakNet 10 and later)
     * @param maxBytes largest decompressed batch accepted
     */
    LargeBatchCompression(CompressionStrategy delegate, boolean raw, int maxBytes) {
        this.delegate = delegate;
        this.zlib = new LimitedZlib(delegate.getCompression(PacketCompressionAlgorithm.ZLIB),
                raw ? Zlib.RAW : Zlib.DEFAULT, maxBytes);
    }

    @Override
    public BatchCompression getCompression(BedrockBatchWrapper wrapper) {
        return wrap(delegate.getCompression(wrapper));
    }

    @Override
    public BatchCompression getCompression(CompressionAlgorithm algorithm) {
        return wrap(delegate.getCompression(algorithm));
    }

    @Override
    public BatchCompression getDefaultCompression() {
        return wrap(delegate.getDefaultCompression());
    }

    private BatchCompression wrap(BatchCompression compression) {
        return compression != null && compression.getAlgorithm() == PacketCompressionAlgorithm.ZLIB ? zlib : compression;
    }

    /** The library's zlib compression with its own inflation cap. */
    private record LimitedZlib(BatchCompression delegate, Zlib zlib, int maxBytes) implements BatchCompression {

        @Override
        public ByteBuf encode(ChannelHandlerContext ctx, ByteBuf msg) throws Exception {
            return delegate.encode(ctx, msg);
        }

        @Override
        public ByteBuf decode(ChannelHandlerContext ctx, ByteBuf msg) throws Exception {
            return zlib.inflate(msg, maxBytes);
        }

        @Override
        public CompressionAlgorithm getAlgorithm() {
            return PacketCompressionAlgorithm.ZLIB;
        }

        @Override
        public void setLevel(int level) {
            delegate.setLevel(level);
        }

        @Override
        public int getLevel() {
            return delegate.getLevel();
        }
    }
}
