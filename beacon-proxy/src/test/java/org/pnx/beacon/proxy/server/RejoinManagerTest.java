package org.pnx.beacon.proxy.server;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.player.ConnectResult.Status;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RejoinManagerTest {

    @Test
    void aSwitchBackThatDidNotStartIsTriedAgain() {
        assertTrue(RejoinManager.retry(Status.SERVER_UNREACHABLE), "the server is still loading");
        assertTrue(RejoinManager.retry(Status.IN_PROGRESS), "the player was switching already");
        assertFalse(RejoinManager.retry(Status.SUCCESS));
        assertFalse(RejoinManager.retry(Status.ALREADY_CONNECTED));
        assertFalse(RejoinManager.retry(Status.CANCELLED), "a plugin said no");
        assertFalse(RejoinManager.retry(Status.PLAYER_DISCONNECTED));
    }
}
