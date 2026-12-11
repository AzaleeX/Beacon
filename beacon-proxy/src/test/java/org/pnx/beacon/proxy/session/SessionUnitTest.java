package org.pnx.beacon.proxy.session;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.proxy.auth.Identity;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionUnitTest {

    @Test
    void parsesJoinAddresses() {
        assertEquals(InetSocketAddress.createUnresolved("play.example.com", 19132),
                ProxiedPlayer.parseHostPort("play.example.com:19132", 1));
        assertEquals(InetSocketAddress.createUnresolved("play.example.com", 19133),
                ProxiedPlayer.parseHostPort("play.example.com", 19133));
        assertEquals(InetSocketAddress.createUnresolved("::1", 19140), ProxiedPlayer.parseHostPort("[::1]:19140", 1));
        // NetherNet clients send the signaling URL as their server address
        assertEquals(InetSocketAddress.createUnresolved("127.0.0.1", 19132),
                ProxiedPlayer.parseHostPort("http://127.0.0.1:19132:19132", 1));
        assertEquals(InetSocketAddress.createUnresolved("play.example.com", 19140),
                ProxiedPlayer.parseHostPort("https://play.example.com:19140/signaling", 1));
        assertEquals(InetSocketAddress.createUnresolved("fe80::1", 19132), ProxiedPlayer.parseHostPort("fe80::1", 19132));
        assertNull(ProxiedPlayer.parseHostPort("", 19132));
        assertNull(ProxiedPlayer.parseHostPort("host:notaport", 19132));
        assertNull(ProxiedPlayer.parseHostPort("host:70000", 19132));
    }

    @Test
    void ticketKeysUseXuidOnlyForVerifiedPlayers() {
        InetSocketAddress address = new InetSocketAddress("127.0.0.1", 50000);
        Identity online = new Identity("Steve", "2535", UUID.randomUUID(), "key", true, "", "", Map.of());
        Identity offline = new Identity("Steve", "", UUID.randomUUID(), "key", false, "", "", Map.of());
        assertEquals("xuid:2535", ProxiedPlayer.ticketKey(online, address));
        assertEquals("name:steve@127.0.0.1", ProxiedPlayer.ticketKey(offline, address));
    }

    @Test
    void ticketsAreSingleUseAndExpire() {
        TransferTickets tickets = new TransferTickets();
        tickets.issue("a", new TransferTickets.Ticket("lobby", null, System.currentTimeMillis() + 10_000));
        tickets.issue("b", new TransferTickets.Ticket("lobby", null, System.currentTimeMillis() - 1));
        assertTrue(tickets.has("a"));
        assertEquals("lobby", tickets.take("a").orElseThrow().server());
        assertTrue(tickets.take("a").isEmpty());
        assertFalse(tickets.has("b"));
        assertTrue(tickets.take("b").isEmpty());
    }

    @Test
    void transfersMatchServersWithoutBlockingLookups() throws Exception {
        InetSocketAddress byIp = new InetSocketAddress("127.0.0.1", 19133);
        InetSocketAddress byName = InetSocketAddress.createUnresolved("survival.internal", 19134);

        assertTrue(ProxiedPlayer.sameAddress(byIp, "127.0.0.1", 19133, null), "same IP literal");
        assertFalse(ProxiedPlayer.sameAddress(byIp, "127.0.0.1", 19140, null), "other port");
        assertTrue(ProxiedPlayer.sameAddress(byName, "SURVIVAL.internal", 19134, null), "configured host name, any case");
        // A host name needs its lookup, which is done off the player's loop and passed in.
        assertFalse(ProxiedPlayer.sameAddress(byIp, "localhost-alias", 19133, null));
        assertTrue(ProxiedPlayer.sameAddress(byIp, "localhost-alias", 19133, java.net.InetAddress.getByName("127.0.0.1")));
        assertFalse(ProxiedPlayer.sameAddress(byName, "10.0.0.5", 19134, null), "unresolved server, other host");
    }
}
