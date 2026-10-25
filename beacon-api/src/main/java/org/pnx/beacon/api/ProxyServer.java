package org.pnx.beacon.api;

import org.pnx.beacon.api.command.CommandManager;
import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.api.event.EventManager;
import org.pnx.beacon.api.messaging.DataStore;
import org.pnx.beacon.api.messaging.Messenger;
import org.pnx.beacon.api.permission.PermissionProvider;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.plugin.PluginManager;
import org.pnx.beacon.api.scheduler.Scheduler;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.api.server.ServerInfo;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/**
 * Entry point of the Beacon API. Every method is thread-safe.
 */
public interface ProxyServer {

    String getVersion();

    Collection<Player> getPlayers();

    int getPlayerCount();

    Optional<Player> getPlayer(String name);

    Optional<Player> getPlayer(UUID uniqueId);

    Collection<BackendServer> getServers();

    Optional<BackendServer> getServer(String name);

    /**
     * Registers a backend server at runtime.
     *
     * @throws IllegalArgumentException if a server with that name already exists
     */
    BackendServer registerServer(ServerInfo info);

    /**
     * Removes a backend server. Players already on it stay connected.
     */
    boolean unregisterServer(String name);

    EventManager getEventManager();

    CommandManager getCommandManager();

    PluginManager getPluginManager();

    Scheduler getScheduler();

    CommandSource getConsole();

    PermissionProvider getPermissionProvider();

    void setPermissionProvider(PermissionProvider provider);

    /** Messages and commands to the servers, over the Beacon link. */
    Messenger getMessenger();

    /** Key-value data shared with every linked server. */
    DataStore getDataStore();

    /** Sends a chat message to every player on the proxy. */
    void broadcast(String message);

    Path getDataDirectory();

    void shutdown(String reason);
}
