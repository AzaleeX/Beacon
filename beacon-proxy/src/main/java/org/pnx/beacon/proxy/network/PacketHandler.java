package org.pnx.beacon.proxy.network;

import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;

/**
 * Receives what arrives on a {@link BedrockConnection}. Always called on the connection's event loop.
 */
public interface PacketHandler {

    /**
     * Handles one packet. {@code wrapper.getPacket()} is decoded for packets in the connection's inbound
     * codec and an {@code UnknownPacket} otherwise; {@code wrapper.getPacketBuffer()} always holds the
     * raw packet, header included. The wrapper is released after this returns: retain anything kept.
     */
    void handle(BedrockPacketWrapper wrapper) throws Exception;

    /** Called after a burst of packets, a good moment to flush what was relayed. */
    default void onReadComplete() {
    }

    /** Called once when the connection is closed, whichever side closed it. */
    default void onDisconnect(String reason) {
    }

    PacketHandler NO_OP = wrapper -> {
    };
}
