package org.pnx.beacon.proxy.session;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.data.payload.chunk.HeightMapDataType;
import org.cloudburstmc.protocol.bedrock.data.payload.chunk.SubChunkHeightmapData;
import org.cloudburstmc.protocol.bedrock.data.payload.chunk.SubChunkPacketData;
import org.cloudburstmc.protocol.bedrock.data.payload.chunk.SubChunkRequestResult;
import org.cloudburstmc.protocol.bedrock.data.payload.common.DimensionType;
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.SubChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.SubChunkRequestPacket;
import org.cloudburstmc.protocol.common.util.VarInts;

import java.util.List;

/**
 * The proxy's own empty world, shown to the client while a fast switch moves it through an intermediate
 * dimension: empty chunks in either chunk mode, all-air sub-chunks, and reading a chunk's mode.
 */
final class EmptyWorld {

    private EmptyWorld() {
    }

    static final DimensionType OVERWORLD = DimensionType.from(0);
    static final DimensionType NETHER = DimensionType.from(1);
    private static final ByteBuf EMPTY_OVERWORLD_CHUNK = emptyChunk(24);
    private static final ByteBuf EMPTY_NETHER_CHUNK = emptyChunk(8);
    private static final ByteBuf EMPTY_END_CHUNK = emptyChunk(16);

    /**
     * Reads from a chunk's header whether its sub-chunks are to be requested, without decoding it: chunk x, z,
     * dimension, sub-chunk count, then the request limit, present only in request mode.
     */
    static boolean requestsSubChunks(ByteBuf chunk) {
        for (int i = 0; i < 4; i++) {
            VarInts.readUnsignedInt(chunk);
        }
        return chunk.readBoolean();
    }

    /** An empty chunk to land on during a dimension change, sent the way the server sends its chunks. */
    static LevelChunkPacket emptyChunkPacket(int x, int z, DimensionType dimension, boolean subChunkRequests) {
        LevelChunkPacket chunk = new LevelChunkPacket();
        chunk.setChunkX(x);
        chunk.setChunkZ(z);
        chunk.setDimension(dimension);
        if (subChunkRequests) {
            // The client sticks to how the server sends chunks: mixing both modes stalls it.
            // A request limit of 0 tells it there is no sub-chunk to ask for.
            chunk.setSubChunksCount(0);
            chunk.setClientNeedsToRequestSubChunks(true);
            chunk.setClientRequestSubChunkLimit(0);
            chunk.setSerializedChunkData(emptyChunkColumn(dimension));
        } else {
            chunk.setSubChunksCount(1);
            chunk.setSerializedChunkData(emptyChunk(dimension));
        }
        return chunk;
    }

    /** Answers a sub-chunk request of the intermediate dimension, as WaterdogPE does: nothing but air. */
    static SubChunkPacket airSubChunks(SubChunkRequestPacket request) {
        SubChunkPacket response = new SubChunkPacket();
        response.setDimensionType(request.getDimensionType());
        response.setCacheEnabled(false);
        response.setCenterPos(request.getCenterPos());
        List<Vector3i> offsets = request.getSubChunkPosOffsetList().isEmpty()
                ? List.of(Vector3i.ZERO) : request.getSubChunkPosOffsetList();
        for (Vector3i offset : offsets) {
            SubChunkHeightmapData heightMap = new SubChunkHeightmapData();
            heightMap.setHeightMapType(HeightMapDataType.NO_DATA);
            heightMap.setRenderHeightMapType(HeightMapDataType.NO_DATA);
            SubChunkPacketData data = new SubChunkPacketData();
            data.setSubChunkPosOffset(offset);
            data.setSubChunkRequestResult(SubChunkRequestResult.SUCCESS_ALL_AIR);
            data.setHeightMapData(heightMap);
            response.getSubChunkData().add(data);
        }
        return response;
    }

    private static ByteBuf emptyChunk(DimensionType dimension) {
        ByteBuf chunk = switch (dimension.getValue()) {
            case 1 -> EMPTY_NETHER_CHUNK;
            case 2 -> EMPTY_END_CHUNK;
            default -> EMPTY_OVERWORLD_CHUNK;
        };
        return chunk.duplicate();
    }

    /** An empty chunk sent in sub-chunk request mode: only its biomes and border blocks, no sub-chunk. */
    private static ByteBuf emptyChunkColumn(DimensionType dimension) {
        // A slice, not skipBytes: the codec writes a buffer up to its writer index from its reader index.
        ByteBuf chunk = emptyChunk(dimension);
        return chunk.slice(2, chunk.readableBytes() - 2);
    }

    /**
     * An empty chunk the client accepts, the one WaterdogPE sends: a single air sub-chunk, then the biomes,
     * one section per 16 blocks of the dimension's height, then no border blocks.
     */
    private static ByteBuf emptyChunk(int biomeSections) {
        ByteBuf buffer = Unpooled.buffer();
        buffer.writeByte(8); // sub-chunk version
        buffer.writeByte(0); // no block storage: all air
        buffer.writeByte((1 << 1) | 1); // biomes: one bit per block, runtime ids
        buffer.writeZero(512); // 4096 blocks, 32 per word
        buffer.writeByte(2); // palette size 1 (zigzag varint)
        buffer.writeByte(0); // biome 0
        for (int i = 1; i < biomeSections; i++) {
            buffer.writeByte((127 << 1) | 1); // same biomes as the section below
        }
        buffer.writeByte(0); // no border blocks
        return Unpooled.unreleasableBuffer(buffer.asReadOnly());
    }
}
