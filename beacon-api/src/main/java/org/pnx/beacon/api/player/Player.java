package org.pnx.beacon.api.player;

import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.api.server.BackendServer;

import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * A player connected to the proxy.
 */
public interface Player extends CommandSource {

    UUID getUniqueId();

    /** Xbox user id, empty for players that are not authenticated with Xbox Live. */
    String getXuid();

    /** Whether the identity was verified against Xbox Live. */
    boolean isAuthenticated();

    InetSocketAddress getAddress();

    int getProtocolVersion();

    String getMinecraftVersion();

    /** Device operating system as reported by the client, e.g. {@code Android}. */
    String getDeviceOs();

    /** Address the player typed to join, e.g. {@code play.example.com:19132}. */
    String getJoinAddress();

    /** RakNet round-trip time in milliseconds, or -1 when unknown. */
    long getPing();

    Optional<BackendServer> getCurrentServer();

    boolean isConnected();

    /**
     * Moves the player to another server.
     * <p>
     * The proxy first checks the target answers before moving the player, so a player is never sent to a
     * server that is down.
     */
    CompletableFuture<ConnectResult> connect(BackendServer server);

    void disconnect(String reason);

    void sendPopup(String message);

    void sendTip(String message);

    void sendTitle(String title, String subtitle, int fadeInTicks, int stayTicks, int fadeOutTicks);
}
