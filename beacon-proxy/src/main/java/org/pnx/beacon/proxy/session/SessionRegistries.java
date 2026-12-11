package org.pnx.beacon.proxy.session;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.packet.AvailableActorIdentifiersPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.BiomeDefinitionListPacket;
import org.cloudburstmc.protocol.bedrock.packet.DimensionDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.ItemRegistryPacket;
import org.cloudburstmc.protocol.bedrock.packet.JigsawStructureDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.TrimDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.VoxelShapesPacket;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32C;

/**
 * Registries a client reads once per connection: every server sends them right after StartGame, so a player
 * moved without reconnecting (a fast switch) would get them a second time. The client does not replace
 * them, it adds the entries again: armor trims, for example, fill the chat with "Overwriting pattern
 * template" errors. The same registry again is therefore dropped; a different one still goes through,
 * since it is the new server's truth, and the caller is told so it can warn.
 * <p>
 * Event loop of the player only.
 */
final class SessionRegistries {

    static final List<Class<? extends BedrockPacket>> TYPES = List.of(
            TrimDataPacket.class,
            ItemRegistryPacket.class,
            BiomeDefinitionListPacket.class,
            AvailableActorIdentifiersPacket.class,
            JigsawStructureDataPacket.class,
            VoxelShapesPacket.class,
            DimensionDataPacket.class);

    enum Verdict {
        /** Not a session registry, or the first one of its kind: forward it. */
        FORWARD,
        /** The client already has exactly this: drop it. */
        DUPLICATE,
        /** The client has another version of it: forward it, the servers disagree. */
        CHANGED
    }

    private final PacketIdSet ids;
    private final Map<Integer, Long> seen = new HashMap<>();

    SessionRegistries(BedrockCodec codec) {
        this.ids = PacketIdSet.of(codec, TYPES);
    }

    /**
     * @param packetId The packet's id
     * @param payload  The packet body, header excluded; only read, never consumed
     */
    /** Whether {@code packetId} is one of the registries; everything else is forwarded unchecked. */
    boolean isRegistry(int packetId) {
        return ids.contains(packetId);
    }

    Verdict check(int packetId, ByteBuf payload) {
        if (!ids.contains(packetId)) {
            return Verdict.FORWARD;
        }
        CRC32C crc = new CRC32C();
        crc.update(payload.nioBuffer(payload.readerIndex(), payload.readableBytes()));
        long checksum = crc.getValue() ^ ((long) payload.readableBytes() << 32);
        Long previous = seen.put(packetId, checksum);
        if (previous == null) {
            return Verdict.FORWARD;
        }
        return previous == checksum ? Verdict.DUPLICATE : Verdict.CHANGED;
    }
}
