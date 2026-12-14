package org.pnx.beacon.proxy.queue;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.player.ConnectResult;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueueManagerTest {

    @Test
    void aSendThatDidNotStartKeepsThePlayerInLine() {
        assertTrue(QueueManager.keepsPlace(ConnectResult.Status.SERVER_UNREACHABLE));
        assertTrue(QueueManager.keepsPlace(ConnectResult.Status.IN_PROGRESS));
    }

    @Test
    void anyOtherOutcomeEndsTheWait() {
        assertFalse(QueueManager.keepsPlace(ConnectResult.Status.SUCCESS));
        assertFalse(QueueManager.keepsPlace(ConnectResult.Status.ALREADY_CONNECTED));
        assertFalse(QueueManager.keepsPlace(ConnectResult.Status.CANCELLED));
        assertFalse(QueueManager.keepsPlace(ConnectResult.Status.PLAYER_DISCONNECTED));
    }
}
