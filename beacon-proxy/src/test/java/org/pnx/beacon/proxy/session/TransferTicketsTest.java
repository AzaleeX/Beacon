package org.pnx.beacon.proxy.session;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransferTicketsTest {

    @Test
    void remoteTicketsAreCapped() {
        TransferTickets tickets = new TransferTickets();
        long later = System.currentTimeMillis() + 60_000;
        for (int i = 0; i < TransferTickets.MAX_TICKETS + 1_000; i++) {
            tickets.applyRemote("player" + i, new TransferTickets.Ticket("games", null, later));
        }
        assertEquals(TransferTickets.MAX_TICKETS, tickets.size());
        tickets.issue("local", new TransferTickets.Ticket("lobby", null, later));
        assertTrue(tickets.take("local").isPresent(), "the proxy's own tickets always go in");
    }

    @Test
    void expiredTicketsMakeRoom() {
        TransferTickets tickets = new TransferTickets();
        long past = System.currentTimeMillis() - 1;
        for (int i = 0; i < TransferTickets.MAX_TICKETS; i++) {
            tickets.applyRemote("old" + i, new TransferTickets.Ticket("games", null, past));
        }
        tickets.applyRemote("fresh", new TransferTickets.Ticket("games", null, System.currentTimeMillis() + 60_000));
        assertTrue(tickets.has("fresh"));
    }
}
