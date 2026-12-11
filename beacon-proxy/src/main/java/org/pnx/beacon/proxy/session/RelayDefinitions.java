package org.pnx.beacon.proxy.session;

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.common.DefinitionRegistry;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Item and block definitions for reading relayed packets. Packets carrying items (dropped items, equipment)
 * cannot be read without item definitions, and since protocol 2259 these come in an ItemRegistryPacket
 * after StartGame, not in StartGame itself. Ids are only passed through, so an id the proxy does not know
 * still reads: it gets a placeholder definition and is written back unchanged.
 */
final class RelayDefinitions {

    private static final String UNKNOWN = "minecraft:unknown";
    private static final DefinitionRegistry<BlockDefinition> BLOCKS = new DefinitionRegistry<>() {
        @Override
        public BlockDefinition getDefinition(int runtimeId) {
            return () -> runtimeId;
        }

        @Override
        public int getRuntimeIdByName(String name) {
            return -1;
        }

        @Override
        public boolean isRegistered(BlockDefinition definition) {
            return true;
        }
    };

    private volatile Known known = new Known(Map.of(), Map.of());
    /** Always the same object, so a helper given it sees the items that arrive later. */
    private final DefinitionRegistry<ItemDefinition> items = new DefinitionRegistry<>() {
        @Override
        public ItemDefinition getDefinition(int runtimeId) {
            ItemDefinition definition = known.byId.get(runtimeId);
            return definition != null ? definition : new SimpleItemDefinition(UNKNOWN, runtimeId, false);
        }

        @Override
        public int getRuntimeIdByName(String name) {
            return known.byName.getOrDefault(name, -1);
        }

        @Override
        public boolean isRegistered(ItemDefinition definition) {
            return true;
        }
    };

    /** Takes the items of an ItemRegistryPacket (or a StartGame of older protocols). */
    void items(List<ItemDefinition> definitions) {
        if (definitions == null || definitions.isEmpty()) {
            return;
        }
        Map<Integer, ItemDefinition> byId = new HashMap<>();
        Map<String, Integer> byName = new HashMap<>();
        for (ItemDefinition definition : definitions) {
            byId.put(definition.getRuntimeId(), definition);
            byName.put(definition.getIdentifier(), definition.getRuntimeId());
        }
        known = new Known(Map.copyOf(byId), Map.copyOf(byName));
    }

    boolean knowsItems() {
        return !known.byId.isEmpty();
    }

    /** A helper for reading what a client sent, with the library's limits. */
    BedrockCodecHelper helper(BedrockCodec codec) {
        return install(codec.createHelper());
    }

    /**
     * A helper for reading what a server sent. Servers are trusted and send registries longer than the
     * library's limits (over 2000 items in an ItemRegistryPacket against a 1536 list limit).
     */
    BedrockCodecHelper serverHelper(BedrockCodec codec) {
        BedrockCodecHelper helper = helper(codec);
        helper.setEncodingSettings(EncodingSettings.UNLIMITED);
        return helper;
    }

    /** Gives {@code helper} these definitions, for reading and writing packets that carry items. */
    BedrockCodecHelper install(BedrockCodecHelper helper) {
        helper.setItemDefinitions(items);
        helper.setBlockDefinitions(BLOCKS);
        return helper;
    }

    private record Known(Map<Integer, ItemDefinition> byId, Map<String, Integer> byName) {
    }
}
