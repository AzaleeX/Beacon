package org.pnx.beacon.proxy.server;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.server.ServerInfo;
import org.pnx.beacon.api.server.ServerStatus;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendServerImplTest {

    private static ServerStatus online() {
        return new ServerStatus(ServerStatus.State.ONLINE, 5, 1, 20, "", System.currentTimeMillis());
    }

    @Test
    void oneLostPingDoesNotTakeAnOnlineServerDown() {
        BackendServerImpl server = new BackendServerImpl(new ServerInfo("lobby", new InetSocketAddress("127.0.0.1", 19133), false));
        assertTrue(server.applyCheck(online(), 2));
        assertFalse(server.applyCheck(ServerPinger.offline(), 2));
        assertEquals(ServerStatus.State.ONLINE, server.getStatus().state());
        assertTrue(server.applyCheck(online(), 2));
        assertFalse(server.applyCheck(ServerPinger.offline(), 2), "a success resets the count");
        assertTrue(server.applyCheck(ServerPinger.offline(), 2));
        assertEquals(ServerStatus.State.OFFLINE, server.getStatus().state());
        assertTrue(server.applyCheck(ServerPinger.offline(), 2), "an offline server stays offline at once");
    }

    @Test
    void aServerNeverSeenIsMarkedOfflineAtOnce() {
        BackendServerImpl server = new BackendServerImpl(new ServerInfo("games", new InetSocketAddress("127.0.0.1", 19134), false));
        assertTrue(server.applyCheck(ServerPinger.offline(), 2));
        assertEquals(ServerStatus.State.OFFLINE, server.getStatus().state());
    }
}
