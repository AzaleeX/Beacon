package org.pnx.beacon.proxy.server;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.config.ConfigException;
import org.pnx.beacon.proxy.config.ConfigLoader;

import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RouterTest {

    private static BeaconConfig config(String strategy, boolean skipFull) throws ConfigException {
        return ConfigLoader.parse(new StringReader("""
                servers:
                  lobby1: {address: "127.0.0.1:19133"}
                  lobby2: {address: "127.0.0.1:19134"}
                  lobby3: {address: "127.0.0.1:19135"}
                  games: {address: "127.0.0.1:19136"}
                groups:
                  lobbies: [lobby1, lobby2, lobby3]
                routing:
                  strategy: %s
                  skip-full: %s
                try: [lobbies, games]
                forced-hosts:
                  "lobby.example.com": lobbies
                forwarding:
                  secret: "0123456789abcdef0123"
                """.formatted(strategy, skipFull)), "test");
    }

    private static ServerRegistry registry(BeaconConfig config) {
        ServerRegistry registry = new ServerRegistry();
        registry.apply(config);
        return registry;
    }

    private static List<String> names(List<BackendServerImpl> servers) {
        return servers.stream().map(BackendServerImpl::getName).toList();
    }

    private static void players(ServerRegistry registry, String server, int count) {
        BackendServerImpl target = registry.get(server).orElseThrow();
        for (int i = 0; i < count; i++) {
            target.addPlayer((Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                    (proxy, method, args) -> method.getName().equals("hashCode") ? System.identityHashCode(proxy)
                            : method.getName().equals("equals") ? proxy == args[0] : null));
        }
    }

    private static void status(ServerRegistry registry, String server, long latency, int online, int max) {
        registry.get(server).orElseThrow().setStatus(new ServerStatus(ServerStatus.State.ONLINE, latency, online, max, "", 1));
    }

    @Test
    void groupsExpandWithTheStrategyAndServersStandForThemselves() throws Exception {
        BeaconConfig config = config("least-players", false);
        ServerRegistry registry = registry(config);
        players(registry, "lobby1", 5);
        players(registry, "lobby2", 1);
        players(registry, "lobby3", 3);
        assertEquals(List.of("lobby2", "lobby3", "lobby1", "games"), names(Router.expand(config, registry, config.tryServers())));
        assertEquals(List.of("games"), names(Router.expand(config, registry, List.of("games"))));
        assertEquals("lobbies", config.forcedHosts().get("lobby.example.com"));
    }

    @Test
    void lowestLatencyAndFirstStrategies() throws Exception {
        BeaconConfig latency = config("lowest-latency", false);
        ServerRegistry registry = registry(latency);
        status(registry, "lobby1", 40, 0, 0);
        status(registry, "lobby2", 5, 0, 0);
        // lobby3 was never checked: unknown latency goes last.
        assertEquals(List.of("lobby2", "lobby1", "lobby3"), names(Router.expand(latency, registry, List.of("lobbies"))));

        BeaconConfig first = config("first", false);
        assertEquals(List.of("lobby1", "lobby2", "lobby3"), names(Router.expand(first, registry, List.of("lobbies"))));
    }

    @Test
    void fullServersGoLast() throws Exception {
        BeaconConfig config = config("first", true);
        ServerRegistry registry = registry(config);
        status(registry, "lobby1", 1, 50, 50);
        status(registry, "lobby2", 1, 10, 50);
        assertTrue(Router.isFull(registry.get("lobby1").orElseThrow()));
        assertEquals(List.of("lobby2", "lobby3", "lobby1"), names(Router.expand(config, registry, List.of("lobbies"))));
    }

    @Test
    void groupsAreValidated() {
        ConfigException error = assertThrows(ConfigException.class, () -> ConfigLoader.parse(new StringReader("""
                servers:
                  lobby: {address: "127.0.0.1:19133"}
                groups:
                  lobby: [lobby]
                  empty: []
                  ghosts: [nowhere]
                routing:
                  strategy: fastest
                try: [lobby, missing]
                forwarding:
                  secret: "0123456789abcdef0123"
                """), "test"));
        String message = error.getMessage();
        assertTrue(message.contains("groups.lobby: a server already has this name"), message);
        assertTrue(message.contains("groups.empty"), message);
        assertTrue(message.contains("unknown server 'nowhere'"), message);
        assertTrue(message.contains("routing.strategy"), message);
        assertTrue(message.contains("try: unknown server 'missing'"), message);
    }
}
