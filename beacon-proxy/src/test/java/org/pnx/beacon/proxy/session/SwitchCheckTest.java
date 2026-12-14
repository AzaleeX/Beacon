package org.pnx.beacon.proxy.session;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.server.ServerHealth;
import org.pnx.beacon.api.server.ServerInfo;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.proxy.server.BackendServerImpl;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SwitchCheckTest {

    private static final long NOW = 1_000_000;

    private static BackendServerImpl server(ServerStatus.State state, Long reportedAt) {
        BackendServerImpl server = new BackendServerImpl(new ServerInfo("games", new InetSocketAddress("127.0.0.1", 19134), false));
        server.setStatus(new ServerStatus(state, 5, 0, 20, "", NOW));
        if (reportedAt != null) {
            server.setHealth(new ServerHealth(20, 10, 1, 2, 0, 20, reportedAt));
        }
        return server;
    }

    @Test
    void aFreshLinkReportSkipsThePing() {
        assertTrue(ProxiedPlayer.provenUp(server(ServerStatus.State.ONLINE, NOW - 1_000), true, NOW));
    }

    @Test
    void anythingLessIsPingedFirst() {
        // Stale report: the server may have frozen or crashed since.
        assertFalse(ProxiedPlayer.provenUp(server(ServerStatus.State.ONLINE, NOW - ProxiedPlayer.FRESH_LINK_MILLIS), true, NOW));
        // No link, or never reported.
        assertFalse(ProxiedPlayer.provenUp(server(ServerStatus.State.ONLINE, NOW - 1_000), false, NOW));
        assertFalse(ProxiedPlayer.provenUp(server(ServerStatus.State.ONLINE, null), true, NOW));
        // Health checks already count it offline.
        assertFalse(ProxiedPlayer.provenUp(server(ServerStatus.State.OFFLINE, NOW - 1_000), true, NOW));
    }
}
