package org.pnx.beacon.proxy.permission;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigPermissionProviderTest {

    private static Player player(String name, String xuid, boolean authenticated) {
        return (Player) java.lang.reflect.Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getXuid" -> xuid;
                    case "isAuthenticated" -> authenticated;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static BeaconConfig.Permissions config() {
        return new BeaconConfig.Permissions(List.of("Admin", "2535400000000001"), List.of("beacon.command.server"),
                Map.of("vip", new BeaconConfig.Group(List.of("beacon.priority.VIP", "beacon.chat.*"), List.of("Alice", "2535400000000002")),
                        "mod", new BeaconConfig.Group(List.of("beacon.command.kick"), List.of("alice"))));
    }

    @Test
    void operatorsDefaultsAndGroupsGrantAsBefore() {
        ConfigPermissionProvider provider = new ConfigPermissionProvider(ConfigPermissionProviderTest::config);
        assertTrue(provider.hasPermission(player("ADMIN", "", false), "anything.at.all"));
        assertTrue(provider.hasPermission(player("Someone", "2535400000000001", true), "anything"));
        // A XUID only counts once Xbox Live vouched for it.
        assertFalse(provider.hasPermission(player("Someone", "2535400000000001", false), "anything"));
        assertTrue(provider.hasPermission(player("Bob", "", false), "BEACON.command.server"));
        assertFalse(provider.hasPermission(player("Bob", "", false), "beacon.command.kick"));
        // Alice is in both groups, by name in any case; wildcards cover what is below them.
        assertTrue(provider.hasPermission(player("alice", "", false), "beacon.priority.vip"));
        assertTrue(provider.hasPermission(player("ALICE", "", false), "beacon.command.kick"));
        assertTrue(provider.hasPermission(player("Alice", "", false), "beacon.chat.bypass"));
        assertTrue(provider.hasPermission(player("Carol", "2535400000000002", true), "beacon.chat.bypass"));
        assertFalse(provider.hasPermission(player("Carol", "2535400000000002", false), "beacon.chat.bypass"));
    }

    @Test
    void aReloadedSectionIsReindexed() {
        AtomicReference<BeaconConfig.Permissions> current = new AtomicReference<>(config());
        ConfigPermissionProvider provider = new ConfigPermissionProvider(current::get);
        assertFalse(provider.hasPermission(player("Dave", "", false), "beacon.command.kick"));
        current.set(new BeaconConfig.Permissions(List.of(), List.of(),
                Map.of("mod", new BeaconConfig.Group(List.of("beacon.command.kick"), List.of("dave")))));
        assertTrue(provider.hasPermission(player("Dave", "", false), "beacon.command.kick"));
    }

    @Test
    void bigGroupsStayCheap() {
        List<String> members = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            members.add("player" + i);
        }
        BeaconConfig.Permissions big = new BeaconConfig.Permissions(List.of(), List.of(),
                Map.of("vip", new BeaconConfig.Group(List.of("beacon.priority.vip"), members)));
        ConfigPermissionProvider provider = new ConfigPermissionProvider(() -> big);
        Player last = player("player19999", "", false);
        Player stranger = player("stranger", "", false);
        long start = System.nanoTime();
        for (int i = 0; i < 100_000; i++) {
            assertTrue(provider.hasPermission(last, "beacon.priority.vip"));
            assertFalse(provider.hasPermission(stranger, "beacon.priority.vip"));
        }
        // A scan of the 20 000 members per check would take minutes here.
        assertTrue(System.nanoTime() - start < 5_000_000_000L);
    }
}
