package org.pnx.beacon.proxy.session;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.packet.AddItemActorPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.junit.jupiter.api.Test;
import org.pnx.beacon.proxy.network.ProtocolCodecs;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class RelayDefinitionsTest {

    private final BedrockCodec codec = new ProtocolCodecs(true).forProtocol(2259).orElseThrow().full();

    private ByteBuf droppedItem(RelayDefinitions definitions, int itemId) {
        AddItemActorPacket packet = new AddItemActorPacket();
        packet.setTargetActorID(7);
        packet.setTargetRuntimeID(7);
        packet.setPosition(Vector3f.ZERO);
        packet.setVelocity(Vector3f.ZERO);
        packet.setItem(ItemData.builder()
                .definition(new SimpleItemDefinition("minecraft:stone", itemId, false))
                .count(3)
                .build());
        ByteBuf buffer = Unpooled.buffer();
        codec.tryEncode(definitions.helper(codec), buffer, packet);
        return buffer;
    }

    private BedrockPacket read(RelayDefinitions definitions, ByteBuf buffer) {
        int id = codec.getPacketDefinition(AddItemActorPacket.class).getId();
        return codec.tryDecode(definitions.helper(codec), buffer, id, PacketRecipient.CLIENT);
    }

    @Test
    void packetsCarryingItemsReadBeforeAnyItemRegistry() {
        // Dropped items used to fail with "getItemDefinitions() is null", so their entity ids were never swapped.
        RelayDefinitions definitions = new RelayDefinitions();
        AddItemActorPacket read = assertInstanceOf(AddItemActorPacket.class, read(definitions, droppedItem(definitions, 42)));
        assertEquals(42, read.getItem().getDefinition().getRuntimeId());
        assertEquals(3, read.getItem().getCount());
    }

    @Test
    void serversMaySendMoreItemsThanTheLibraryLimit() {
        RelayDefinitions definitions = new RelayDefinitions();
        org.cloudburstmc.protocol.bedrock.packet.ItemRegistryPacket registry =
                new org.cloudburstmc.protocol.bedrock.packet.ItemRegistryPacket();
        for (int i = 0; i < 2109; i++) {
            registry.getItemData().add(new SimpleItemDefinition("test:item_" + i, i, false));
        }
        ByteBuf buffer = Unpooled.buffer();
        codec.tryEncode(definitions.serverHelper(codec), buffer, registry);
        int id = codec.getPacketDefinition(registry.getClass()).getId();
        var read = assertInstanceOf(registry.getClass(),
                codec.tryDecode(definitions.serverHelper(codec), buffer, id, PacketRecipient.CLIENT));
        assertEquals(2109, read.getItemData().size());
    }

    @Test
    void knownItemsKeepTheirDefinition() {
        RelayDefinitions definitions = new RelayDefinitions();
        definitions.items(List.of(new SimpleItemDefinition("minecraft:diamond", 42, false)));
        AddItemActorPacket read = assertInstanceOf(AddItemActorPacket.class, read(definitions, droppedItem(definitions, 42)));
        assertEquals("minecraft:diamond", read.getItem().getDefinition().getIdentifier());
    }
}
