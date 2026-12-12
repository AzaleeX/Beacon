package org.pnx.beacon.proxy.network;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.data.CompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.BatchCompression;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionStrategy;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.NoopCompression;

/**
 * Sends small batches uncompressed, like the vanilla server's compression threshold. Most of what a
 * proxy relays is tiny (movement, entity updates, latency probes): deflating it costs CPU on every
 * packet for a few bytes saved at most. Only for protocols whose batches name their algorithm (649 and
 * later), where a peer reads an uncompressed batch as such.
 */
final class SmallBatchBypass implements CompressionStrategy {

    private static final BatchCompression NONE = new NoopCompression();

    private final CompressionStrategy delegate;
    private final int threshold;

    SmallBatchBypass(CompressionStrategy delegate, int threshold) {
        this.delegate = delegate;
        this.threshold = threshold;
    }

    @Override
    public BatchCompression getCompression(BedrockBatchWrapper wrapper) {
        ByteBuf uncompressed = wrapper.getUncompressed();
        if (uncompressed != null && uncompressed.readableBytes() < threshold) {
            return NONE;
        }
        return delegate.getCompression(wrapper);
    }

    @Override
    public BatchCompression getCompression(CompressionAlgorithm algorithm) {
        return delegate.getCompression(algorithm);
    }

    @Override
    public BatchCompression getDefaultCompression() {
        return delegate.getDefaultCompression();
    }
}
