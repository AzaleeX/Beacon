package org.pnx.beacon.proxy.session;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * Remembers where a player that is reconnecting through the proxy should land.
 * <p>
 * Switching servers sends the client a transfer back to the proxy itself. When it logs in again, the
 * ticket routes it straight to the target server instead of the {@code try} list.
 */
public final class TransferTickets {

    /**
     * @param server       target server name
     * @param notice       chat message shown once the player arrived, or null
     * @param expiresAtMillis epoch milliseconds after which the ticket is ignored
     */
    /** @param from the server the player leaves, "" when unknown (older cluster peers send none) */
    public record Ticket(String server, String notice, long expiresAtMillis, String from) {

        public Ticket(String server, String notice, long expiresAtMillis) {
            this(server, notice, expiresAtMillis, "");
        }
    }

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    /**
     * Tickets kept at most. Each player has one at a time, but a cluster peer sends its own: a faulty or
     * misbehaving one must not grow this without end between two cleanups.
     */
    static final int MAX_TICKETS = 100_000;
    private volatile BiConsumer<String, Ticket> issued = (key, ticket) -> {
    };

    public void issue(String key, Ticket ticket) {
        tickets.put(key, ticket);
        issued.accept(key, ticket);
    }

    /** Told about every ticket issued here, so the other proxies of a cluster honour it too. */
    public void onIssue(BiConsumer<String, Ticket> issued) {
        this.issued = issued;
    }

    /** A ticket issued by another proxy of the cluster. */
    public void applyRemote(String key, Ticket ticket) {
        if (key == null || ticket == null || ticket.server() == null) {
            return;
        }
        if (tickets.size() >= MAX_TICKETS && !tickets.containsKey(key)) {
            cleanup();
            if (tickets.size() >= MAX_TICKETS) {
                return;
            }
        }
        tickets.put(key, ticket);
    }

    int size() {
        return tickets.size();
    }

    /** Removes and returns the ticket for {@code key} when it has not expired. */
    public Optional<Ticket> take(String key) {
        Ticket ticket = tickets.remove(key);
        if (ticket == null || ticket.expiresAtMillis() < System.currentTimeMillis()) {
            return Optional.empty();
        }
        return Optional.of(ticket);
    }

    public boolean has(String key) {
        Ticket ticket = tickets.get(key);
        return ticket != null && ticket.expiresAtMillis() >= System.currentTimeMillis();
    }

    public void cleanup() {
        long now = System.currentTimeMillis();
        tickets.values().removeIf(ticket -> ticket.expiresAtMillis() < now);
    }
}
