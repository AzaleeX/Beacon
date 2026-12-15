package org.pnx.beacon.proxy.server;

import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.session.ProxiedPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sends players back to the server they were on once it is up again after going down (crash, restart, stop).
 * <p>
 * A player who lands on a fallback server is remembered with the server they left. A server that stays up
 * kicked them for a reason of its own, so they are forgotten after a few seconds; one that goes down gets
 * them back as soon as its health check sees it online again, unless they moved somewhere else meanwhile.
 * Players are remembered by id, so this survives the reconnect that takes them to the fallback server.
 */
public final class RejoinManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(RejoinManager.class);
    /** How long a server has to go down after a player left it for that to count as the reason. */
    private static final long DOWN_WINDOW_MILLIS = 15_000;

    private static final class Pending {
        final String server;
        final long since = System.currentTimeMillis();
        boolean down;
        boolean told;

        Pending(String server, boolean down) {
            this.server = server;
            this.down = down;
        }
    }

    private final BeaconProxy proxy;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    public RejoinManager(BeaconProxy proxy) {
        this.proxy = proxy;
    }

    /**
     * {@code player} was moved off {@code server}; {@code down} when the connection was lost rather than closed
     * by the server.
     */
    public void remember(Player player, BackendServerImpl server, boolean down) {
        if (proxy.config().fallback().rejoin()) {
            pending.put(player.getUniqueId(), new Pending(server.getName(), down));
        }
    }

    public void forget(UUID player) {
        pending.remove(player);
    }

    /** Players waiting to get back, for tests and status. */
    public int size() {
        return pending.size();
    }

    /** Called every few seconds: sends back whoever's server is up again. */
    public void tick() {
        BeaconConfig config = proxy.config();
        long now = System.currentTimeMillis();
        pending.entrySet().removeIf(entry -> {
            Pending wait = entry.getValue();
            Optional<BackendServerImpl> server = proxy.servers().get(wait.server);
            if (server.isEmpty() || now - wait.since > config.fallback().rejoinSeconds() * 1000L) {
                return true;
            }
            boolean available = server.get().getStatus().isAvailable() && !proxy.maintenance().isServer(wait.server);
            if (!wait.down) {
                if (!available) {
                    wait.down = true;
                } else {
                    return now - wait.since > DOWN_WINDOW_MILLIS;
                }
            }
            Optional<Player> player = proxy.getPlayer(entry.getKey());
            if (player.isEmpty() || !(player.get() instanceof ProxiedPlayer online)) {
                return false; // reconnecting to the fallback server, or gone for good: the timeout settles it
            }
            if (online.getCurrentServer().map(current -> !isFallback(config, current.getName())).orElse(false)) {
                return true; // they went somewhere else on their own
            }
            if (!wait.told) {
                wait.told = true;
                online.sendMessage(config.messages().get("rejoin-waiting", "server", wait.server));
            }
            if (!available) {
                return false;
            }
            LOGGER.info("{} goes back to {}, which is up again", online.getName(), wait.server);
            UUID id = entry.getKey();
            online.connect(server.get(), config.messages().get("rejoined", "server", wait.server))
                    .thenAccept(result -> {
                        if (retry(result.status())) {
                            // The entry was dropped when the switch began: the player used to stay on the
                            // fallback server for good when it did not start. The next tick tries again,
                            // until the rejoin timeout.
                            pending.putIfAbsent(id, wait);
                        }
                    });
            return true;
        });
    }

    /**
     * Whether a switch back that did not happen is worth another try: the server did not answer yet (it
     * may still be loading), or the player was in the middle of another switch.
     */
    static boolean retry(org.pnx.beacon.api.player.ConnectResult.Status status) {
        return status == org.pnx.beacon.api.player.ConnectResult.Status.SERVER_UNREACHABLE
                || status == org.pnx.beacon.api.player.ConnectResult.Status.IN_PROGRESS;
    }

    private static boolean isFallback(BeaconConfig config, String server) {
        return config.fallbackServers().stream().anyMatch(name -> name.equalsIgnoreCase(server));
    }
}
