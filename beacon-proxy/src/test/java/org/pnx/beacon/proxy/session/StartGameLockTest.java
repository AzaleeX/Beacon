package org.pnx.beacon.proxy.session;

import org.cloudburstmc.protocol.bedrock.data.ServerAuthMovementMode;
import org.cloudburstmc.protocol.bedrock.data.SyncedPlayerMovementSettings;
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartGameLockTest {

    private static StartGamePacket start(boolean hashed, long checksum, int rewind) {
        StartGamePacket start = new StartGamePacket();
        start.setBlockNetworkIdsAreHashes(hashed);
        start.setServerBlockTypeRegistryChecksum(checksum);
        start.setMovementSettings(new SyncedPlayerMovementSettings(ServerAuthMovementMode.SERVER_AUTHORITATIVE_V3, rewind, true));
        return start;
    }

    @Test
    void sameServersAreCompatible() {
        assertNull(StartGameLock.of(start(true, 7, 20)).differences(StartGameLock.of(start(true, 7, 20))));
    }

    @Test
    void differentNumberingOrMovementIsNot() {
        StartGameLock first = StartGameLock.of(start(true, 7, 20));
        String differences = first.differences(StartGameLock.of(start(false, 8, 40)));
        assertNotNull(differences);
        assertTrue(differences.contains("hashed block ids"));
        assertTrue(differences.contains("block registry checksum"));
        assertTrue(differences.contains("movement settings"));
    }
}
