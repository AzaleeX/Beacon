package org.pnx.beacon.proxy.session;

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketDefinition;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;

import java.util.Collection;

/**
 * A set of Bedrock packet ids, tested once per relayed packet: a plain table indexed by id, so the hot path
 * neither boxes the id nor hashes it. Packet ids are 10 bits on the wire.
 */
final class PacketIdSet {

    static final PacketIdSet EMPTY = new PacketIdSet(new boolean[0]);
    private static final int MAX_ID = 1024;

    private final boolean[] ids;

    private PacketIdSet(boolean[] ids) {
        this.ids = ids;
    }

    static PacketIdSet of(Collection<Integer> ids) {
        boolean[] table = new boolean[MAX_ID];
        boolean any = false;
        for (int id : ids) {
            if (id >= 0 && id < MAX_ID) {
                table[id] = true;
                any = true;
            }
        }
        return any ? new PacketIdSet(table) : EMPTY;
    }

    /** The ids of {@code types} in {@code codec}; types missing from that protocol version are skipped. */
    static PacketIdSet of(BedrockCodec codec, Collection<Class<? extends BedrockPacket>> types) {
        java.util.List<Integer> found = new java.util.ArrayList<>();
        for (Class<? extends BedrockPacket> type : types) {
            int id = idOf(codec, type);
            if (id >= 0) {
                found.add(id);
            }
        }
        return of(found);
    }

    /** The id of {@code type} in {@code codec}, or -1 when that protocol version has no such packet. */
    static int idOf(BedrockCodec codec, Class<? extends BedrockPacket> type) {
        try {
            BedrockPacketDefinition<?> definition = codec.getPacketDefinition(type);
            return definition == null ? -1 : definition.getId();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    boolean contains(int id) {
        return id >= 0 && id < ids.length && ids[id];
    }

    boolean isEmpty() {
        return ids.length == 0;
    }
}
