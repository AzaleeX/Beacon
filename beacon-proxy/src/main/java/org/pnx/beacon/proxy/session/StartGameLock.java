package org.pnx.beacon.proxy.session;

import org.cloudburstmc.protocol.bedrock.data.SyncedPlayerMovementSettings;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.TreeSet;

/**
 * What the client locks in with its first StartGame and keeps until it reconnects: how movement and inventories
 * work, and how blocks and items are numbered. A fast switch keeps the connection, so the new server must agree
 * on all of it; otherwise its chunks and items are read with the old server's numbering and come out corrupted.
 * Same idea as WaterdogPE's StartGameSettings.
 */
record StartGameLock(SyncedPlayerMovementSettings movement, boolean inventoriesServerAuthoritative,
                     boolean blockIdsHashed, long blockRegistryChecksum, TreeSet<String> customBlocks,
                     Map<String, Integer> items) {

    static StartGameLock of(StartGamePacket start) {
        TreeSet<String> blocks = new TreeSet<>();
        start.getBlockProperties().forEach(block -> blocks.add(block.getName()));
        Map<String, Integer> items = new HashMap<>();
        for (ItemDefinition item : start.getItemDefinitions()) {
            items.put(item.getIdentifier(), item.getRuntimeId());
        }
        return new StartGameLock(start.getMovementSettings(), start.isEnableItemStackNetManager(),
                start.isBlockNetworkIdsAreHashes(), start.getServerBlockTypeRegistryChecksum(), blocks, items);
    }

    /** What {@code other} changes in the locked settings; null when it changes nothing. */
    String differences(StartGameLock other) {
        StringJoiner differences = new StringJoiner(", ");
        if (!Objects.equals(movement, other.movement)) {
            differences.add("movement settings " + movement + " != " + other.movement);
        }
        if (inventoriesServerAuthoritative != other.inventoriesServerAuthoritative) {
            differences.add("server authoritative inventories " + inventoriesServerAuthoritative + " != "
                    + other.inventoriesServerAuthoritative);
        }
        if (blockIdsHashed != other.blockIdsHashed) {
            differences.add("hashed block ids " + blockIdsHashed + " != " + other.blockIdsHashed);
        }
        if (blockRegistryChecksum != other.blockRegistryChecksum) {
            differences.add("block registry checksum " + blockRegistryChecksum + " != " + other.blockRegistryChecksum);
        }
        if (!customBlocks.equals(other.customBlocks)) {
            differences.add("custom blocks differ (" + customBlocks.size() + " / " + other.customBlocks.size() + ")");
        }
        if (!items.equals(other.items)) {
            long renumbered = items.entrySet().stream()
                    .filter(item -> !item.getValue().equals(other.items.get(item.getKey()))).count();
            differences.add("item ids differ (" + renumbered + " of " + items.size() + " items, "
                    + other.items.size() + " on the new server)");
        }
        return differences.length() == 0 ? null : differences.toString();
    }
}
