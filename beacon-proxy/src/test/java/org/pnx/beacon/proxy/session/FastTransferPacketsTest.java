package org.pnx.beacon.proxy.session;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.payload.chunk.SubChunkRequestResult;
import org.cloudburstmc.protocol.bedrock.data.payload.common.DimensionType;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.SubChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.SubChunkRequestPacket;
import org.junit.jupiter.api.Test;
import org.pnx.beacon.proxy.network.ProtocolCodecs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The packets a fast switch makes up go through the real serializers and read back the same. */
class FastTransferPacketsTest {

    private static final BedrockCodec CODEC = new ProtocolCodecs(true).forProtocol(2193).orElseThrow().full();

    @Test
    void emptyChunksMatchTheServersChunkMode() {
        LevelChunkPacket requested = roundTrip(EmptyWorld.emptyChunkPacket(3, -4, DimensionType.from(0), true));
        assertTrue(requested.isClientNeedsToRequestSubChunks());
        assertEquals(0, requested.getClientRequestSubChunkLimit());
        assertEquals(0, requested.getSubChunksCount());
        assertEquals(3, requested.getChunkX());
        assertEquals(-4, requested.getChunkZ());

        LevelChunkPacket inline = roundTrip(EmptyWorld.emptyChunkPacket(0, 0, DimensionType.from(0), false));
        assertFalse(inline.isClientNeedsToRequestSubChunks());
        assertEquals(1, inline.getSubChunksCount());
        // Request mode leaves out the sub-chunk (version and storage count bytes), nothing else.
        assertEquals(EmptyWorld.emptyChunkPacket(0, 0, DimensionType.from(0), false).getSerializedChunkData().readableBytes() - 2,
                EmptyWorld.emptyChunkPacket(0, 0, DimensionType.from(0), true).getSerializedChunkData().readableBytes());
    }

    @Test
    void theChunkModeIsReadFromTheChunkHeader() {
        for (boolean requested : new boolean[]{true, false}) {
            ByteBuf encoded = Unpooled.buffer();
            CODEC.tryEncode(CODEC.createHelper(), encoded,
                    EmptyWorld.emptyChunkPacket(-300, 70000, DimensionType.from(0), requested));
            assertEquals(requested, EmptyWorld.requestsSubChunks(encoded));
        }
    }

    @Test
    void subChunkRequestsOfTheIntermediateDimensionGetAir() {
        SubChunkRequestPacket request = new SubChunkRequestPacket();
        request.setDimensionType(DimensionType.from(1));
        request.setCenterPos(Vector3i.from(10, 4, -2));
        request.getSubChunkPosOffsetList().add(Vector3i.from(0, 0, 0));
        request.getSubChunkPosOffsetList().add(Vector3i.from(1, -1, 0));

        SubChunkPacket response = roundTrip(EmptyWorld.airSubChunks(request));
        assertEquals(Vector3i.from(10, 4, -2), response.getCenterPos());
        assertEquals(2, response.getSubChunkData().size());
        response.getSubChunkData().forEach(data ->
                assertEquals(SubChunkRequestResult.SUCCESS_ALL_AIR, data.getSubChunkRequestResult()));
        assertEquals(Vector3i.from(1, -1, 0), response.getSubChunkData().get(1).getSubChunkPosOffset());
    }

    @Test
    void screenResetsGoThroughEverySupportedVersion() {
        ProtocolCodecs codecs = new ProtocolCodecs(true);
        for (int protocol : codecs.protocolVersions()) {
            BedrockCodec codec = codecs.forProtocol(protocol).orElseThrow().full();
            WorldTracker.Leftover[] byId = WorldTracker.Leftover.byId(codec);
            for (WorldTracker.Leftover kind : WorldTracker.Leftover.values()) {
                BedrockPacket reset = WorldTracker.reset(kind);
                var definition = codec.getPacketDefinition(reset.getClass());
                if (definition == null) {
                    continue; // a packet this version does not have
                }
                ByteBuf buffer = Unpooled.buffer();
                codec.tryEncode(codec.createHelper(), buffer, reset);
                BedrockPacket read = codec.tryDecode(codec.createHelper(), buffer, definition.getId(), PacketRecipient.CLIENT);
                assertEquals(reset.getClass(), read.getClass(), kind + " in protocol " + protocol);
                assertEquals(0, buffer.readableBytes(), kind + " read whole in protocol " + protocol);
            }
            int title = codec.getPacketDefinition(org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket.class).getId();
            assertEquals(WorldTracker.Leftover.TITLE, byId[title]);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends BedrockPacket> T roundTrip(T packet) {
        ByteBuf buffer = Unpooled.buffer();
        int id = CODEC.getPacketDefinition(packet.getClass()).getId();
        CODEC.tryEncode(CODEC.createHelper(), buffer, packet);
        return (T) CODEC.tryDecode(CODEC.createHelper(), buffer, id, PacketRecipient.CLIENT);
    }
}
