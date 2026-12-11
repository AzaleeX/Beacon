package org.pnx.beacon.proxy.session;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class KickReasonTest {

    @Test
    void translationKeysBecomeReadable() {
        assertEquals("you are not whitelisted on this server", BackendConnection.readable("disconnectionScreen.notAllowed"));
        assertEquals("the server is full", BackendConnection.readable("%disconnectionScreen.serverFull"));
        assertEquals("some new reason", BackendConnection.readable("disconnectionScreen.someNewReason"));
    }

    @Test
    void plainReasonsAreKept() {
        assertEquals("Banned: cheating", BackendConnection.readable("Banned: cheating"));
        assertEquals("§cServer restarting", BackendConnection.readable("§cServer restarting"));
    }
}
