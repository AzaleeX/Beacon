package org.pnx.beacon.proxy.network;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.cloudburstmc.protocol.bedrock.codec.compat.BedrockCompat;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A channel that is not RakNet gets the NetherNet pipeline: messages are bare batches. */
class NetherNetPipelineTest {

    @Test
    void readsTheFirstPacketOfANetherNetClient() {
        List<BedrockPacket> received = new ArrayList<>();
        AtomicReference<BedrockConnection> connection = new AtomicReference<>();
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(new BedrockChannelSetup(true, "player/", BedrockCompat.CODEC, BedrockCompat.CODEC,
                c -> {
                    connection.set(c);
                    c.setHandler(wrapper -> received.add(wrapper.getPacket()));
                }));

        // What Minecraft 1.26.70 sends first over NetherNet: RequestNetworkSettings, protocol 2259.
        channel.writeInbound(Unpooled.wrappedBuffer(ByteBufUtil.decodeHexDump("06c101000008d3")));

        assertEquals(1, received.size());
        RequestNetworkSettingsPacket request = assertInstanceOf(RequestNetworkSettingsPacket.class, received.getFirst());
        assertEquals(2259, request.getClientNetworkVersion());

        ProtocolCodecs.Codecs codecs = new ProtocolCodecs(true).forProtocol(2259).orElseThrow();
        connection.get().setCodecs(codecs.full(), codecs.playerInbound());
        NetworkSettingsPacket settings = new NetworkSettingsPacket();
        settings.setCompressionThreshold(1);
        settings.setCompressionAlgorithm(PacketCompressionAlgorithm.ZLIB);
        connection.get().sendImmediately(settings);
        channel.runPendingTasks();
        Object out = channel.readOutbound();
        assertNotNull(out, "the answer reaches the transport");
        ByteBuf bytes = assertInstanceOf(ByteBuf.class, out, "the transport only sends bytes");
        // An uncompressed batch: length 3 (2 header bytes and the payload start), NetworkSettings is id 143.
        assertEquals((byte) 0x8f, bytes.getByte(bytes.readerIndex() + 1), ByteBufUtil.hexDump(bytes));
        assertTrue(bytes.readableBytes() > 2);
        bytes.release();
        channel.finishAndReleaseAll();
    }
}
