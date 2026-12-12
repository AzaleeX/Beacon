package org.pnx.beacon.proxy.network;

import io.netty.buffer.Unpooled;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.BatchCompression;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.NoopCompression;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.SimpleCompressionStrategy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class SmallBatchBypassTest {

    @Test
    void smallBatchesSkipCompression() {
        BatchCompression zlib = new NoopCompression() {
            @Override
            public org.cloudburstmc.protocol.bedrock.data.CompressionAlgorithm getAlgorithm() {
                return PacketCompressionAlgorithm.ZLIB;
            }
        };
        SmallBatchBypass strategy = new SmallBatchBypass(new SimpleCompressionStrategy(zlib), 256);

        BedrockBatchWrapper small = BedrockBatchWrapper.newInstance(null, Unpooled.wrappedBuffer(new byte[40]));
        BedrockBatchWrapper large = BedrockBatchWrapper.newInstance(null, Unpooled.wrappedBuffer(new byte[4096]));
        try {
            assertEquals(PacketCompressionAlgorithm.NONE, strategy.getCompression(small).getAlgorithm());
            assertSame(zlib, strategy.getCompression(large), "big batches are still compressed");
            assertSame(zlib, strategy.getDefaultCompression());
        } finally {
            small.release();
            large.release();
        }
    }
}
