package org.pnx.beacon.proxy.server;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.server.ServerInfo;

import java.net.InetSocketAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServerRegistryTest {

    private static ServerInfo info(String name, int port) {
        return new ServerInfo(name, InetSocketAddress.createUnresolved("127.0.0.1", port), false);
    }

    @Test
    void listingFollowsChangesInOrderAndCannotBeChanged() {
        ServerRegistry registry = new ServerRegistry();
        registry.register(info("lobby", 1));
        registry.register(info("games", 2));
        registry.registerDynamic(info("games-1", 3), "games");
        assertEquals(List.of("lobby", "games", "games-1"), registry.all().stream().map(BackendServerImpl::getName).toList());
        assertEquals(List.of("games-1"), registry.dynamicMembers("GAMES"));
        assertEquals(List.of(), registry.dynamicMembers("lobby"));
        assertThrows(UnsupportedOperationException.class, () -> registry.all().clear());

        registry.unregister("games-1");
        assertEquals(List.of("lobby", "games"), registry.all().stream().map(BackendServerImpl::getName).toList());
        assertEquals(List.of(), registry.dynamicMembers("games"));
    }
}
