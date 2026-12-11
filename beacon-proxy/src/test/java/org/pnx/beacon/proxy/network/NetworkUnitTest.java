package org.pnx.beacon.proxy.network;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.BatchCompression;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionStrategy;
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockChannelInitializer;
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.zip.DataFormatException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NetworkUnitTest {

    @Test
    void disconnectScreensGetTextWithoutFormattingCodes() {
        assertEquals("You are banned from this network.\nReason: grief",
                BedrockConnection.plainText("§cYou are banned from this network.\n§7Reason: §fgrief"));
        assertEquals("plain", BedrockConnection.plainText("plain§"));
        assertEquals("", BedrockConnection.plainText(null));
    }

    @Test
    void knownProtocolsUseTheirOwnCodec() {
        ProtocolCodecs codecs = new ProtocolCodecs(true);
        int latest = codecs.latest().getProtocolVersion();
        ProtocolCodecs.Codecs exact = codecs.forProtocol(latest).orElseThrow();
        assertTrue(exact.exact());
        assertEquals(latest, exact.protocolVersion());
    }

    @Test
    void unknownProtocolsBorrowTheClosestOlderCodec() {
        ProtocolCodecs codecs = new ProtocolCodecs(true);
        // PowerNukkitX runs protocol 2193, which the library only knows as 2192.
        ProtocolCodecs.Codecs pnx = codecs.forProtocol(2193).orElseThrow();
        assertFalse(pnx.exact());
        assertEquals(2193, pnx.protocolVersion());
        assertEquals("1.26.50", pnx.minecraftVersion());

        assertTrue(codecs.forProtocol(codecs.latest().getProtocolVersion() + 50).isPresent());
        assertTrue(codecs.forProtocol(100).isEmpty());
        assertTrue(codecs.isTooOld(100));
        assertTrue(new ProtocolCodecs(false).forProtocol(2193).isEmpty());
    }

    @Test
    void inboundCodecsOnlyDecodeWhatTheProxyActsOn() {
        ProtocolCodecs.Codecs codecs = new ProtocolCodecs(true).forProtocol(2193).orElseThrow();
        assertNotNull(codecs.playerInbound().getPacketDefinition(LoginPacket.class));
        assertNull(codecs.playerInbound().getPacketDefinition(TextPacket.class));
        assertNull(codecs.playerInbound().getPacketDefinition(MovePlayerPacket.class));
        assertNotNull(codecs.backendInbound().getPacketDefinition(DisconnectPacket.class));
        assertNull(codecs.backendInbound().getPacketDefinition(TextPacket.class));
        assertNotNull(codecs.full().getPacketDefinition(TextPacket.class));
    }

    @Test
    void limitsConnectionsPerAddress() throws Exception {
        ConnectionLimiter limiter = new ConnectionLimiter(2, 0);
        InetAddress ip = InetAddress.getByName("192.0.2.1");
        assertTrue(limiter.tryOpen(ip));
        assertTrue(limiter.tryOpen(ip));
        assertFalse(limiter.tryOpen(ip));
        assertTrue(limiter.tryOpen(InetAddress.getByName("192.0.2.2")));
        limiter.close(ip);
        assertTrue(limiter.tryOpen(ip));
    }

    @Test
    void limitsLoginsPerMinute() throws Exception {
        ConnectionLimiter limiter = new ConnectionLimiter(0, 3);
        InetAddress ip = InetAddress.getByName("192.0.2.1");
        long now = System.nanoTime();
        assertTrue(limiter.tryLogin(ip, now));
        assertTrue(limiter.tryLogin(ip, now + 1));
        assertTrue(limiter.tryLogin(ip, now + 2));
        assertFalse(limiter.tryLogin(ip, now + 3));
        assertTrue(limiter.tryLogin(ip, now + TimeUnit.SECONDS.toNanos(61)));
    }

    @Test
    void zeroDisablesLimits() throws Exception {
        ConnectionLimiter limiter = new ConnectionLimiter(0, 0);
        InetAddress ip = InetAddress.getByName("192.0.2.1");
        for (int i = 0; i < 100; i++) {
            assertTrue(limiter.tryOpen(ip));
            assertTrue(limiter.tryLogin(ip));
        }
    }

    @Test
    void backendBatchesMayExceedTheLibraryCap() throws Exception {
        CompressionStrategy library = BedrockChannelInitializer.getCompression(PacketCompressionAlgorithm.ZLIB, 11, false);
        BatchCompression zlib = library.getCompression(PacketCompressionAlgorithm.ZLIB);

        int size = 12 * 1024 * 1024;
        ByteBuf payload = Unpooled.wrappedBuffer(new byte[size]);
        ByteBuf deflated = Unpooled.buffer();
        org.cloudburstmc.protocol.common.util.Zlib.RAW.deflate(payload, deflated, 7);

        assertThrows(DataFormatException.class, () -> zlib.decode(null, deflated.retainedDuplicate()));

        BatchCompression large = new LargeBatchCompression(library, true, 64 * 1024 * 1024)
                .getCompression(PacketCompressionAlgorithm.ZLIB);
        ByteBuf inflated = large.decode(null, deflated.retainedDuplicate());
        assertEquals(size, inflated.readableBytes());
        inflated.release();

        BatchCompression capped = new LargeBatchCompression(library, true, 1024 * 1024)
                .getCompression(PacketCompressionAlgorithm.ZLIB);
        assertThrows(DataFormatException.class, () -> capped.decode(null, deflated.retainedDuplicate()));
        deflated.release();
    }
}
