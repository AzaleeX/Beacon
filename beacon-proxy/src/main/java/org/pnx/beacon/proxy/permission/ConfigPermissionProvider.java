package org.pnx.beacon.proxy.permission;

import org.pnx.beacon.api.permission.PermissionProvider;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Permissions from the {@code permissions} section of the config: operators have every permission,
 * everyone has the {@code default} ones, and members of a group have the group's. An entry ending in {@code .*} grants everything below it.
 * <p>
 * Checks run often (several per chat message, one per command each time a server sends its command list),
 * so the section is indexed once per configuration: who is an operator and which groups a player is in
 * are map lookups, not scans of every member list.
 */
public final class ConfigPermissionProvider implements PermissionProvider {

    private final Supplier<BeaconConfig.Permissions> permissions;
    private volatile Index index;

    public ConfigPermissionProvider(Supplier<BeaconConfig.Permissions> permissions) {
        this.permissions = permissions;
    }

    @Override
    public boolean hasPermission(Player player, String permission) {
        Index current = index();
        String name = player.getName().toLowerCase(Locale.ROOT);
        String xuid = player.isAuthenticated() ? player.getXuid() : null;
        if (current.operatorNames.contains(name) || (xuid != null && current.operatorIds.contains(xuid))) {
            return true;
        }
        String wanted = permission.toLowerCase(Locale.ROOT);
        if (grants(current.defaults, wanted)) {
            return true;
        }
        List<List<String>> byName = current.byName.get(name);
        if (byName != null) {
            for (List<String> granted : byName) {
                if (grants(granted, wanted)) {
                    return true;
                }
            }
        }
        List<List<String>> byId = xuid == null ? null : current.byId.get(xuid);
        if (byId != null) {
            for (List<String> granted : byId) {
                if (grants(granted, wanted)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The index of the current section; rebuilt when a reload replaced it. */
    private Index index() {
        BeaconConfig.Permissions config = permissions.get();
        Index current = index;
        if (current == null || current.source != config) {
            current = new Index(config);
            index = current;
        }
        return current;
    }

    private static boolean grants(List<String> granted, String wanted) {
        for (String entry : granted) {
            if (matches(entry, wanted)) {
                return true;
            }
        }
        return false;
    }

    static boolean matches(String granted, String wanted) {
        if (granted.equals("*") || granted.equals(wanted)) {
            return true;
        }
        return granted.endsWith(".*") && wanted.startsWith(granted.substring(0, granted.length() - 1));
    }

    /** One configuration's permissions, lower-cased and keyed by member. */
    private static final class Index {

        final BeaconConfig.Permissions source;
        final Set<String> operatorNames = new HashSet<>();
        /** XUIDs are matched exactly, as the config lists them. */
        final Set<String> operatorIds = new HashSet<>();
        final List<String> defaults;
        /** For each member, as a lower-case name or an exact XUID, the permission lists of their groups. */
        final Map<String, List<List<String>>> byName = new HashMap<>();
        final Map<String, List<List<String>>> byId = new HashMap<>();

        Index(BeaconConfig.Permissions config) {
            this.source = config;
            for (String operator : config.operators()) {
                operatorNames.add(operator.toLowerCase(Locale.ROOT));
                operatorIds.add(operator);
            }
            this.defaults = lower(config.defaults());
            for (BeaconConfig.Group group : config.groups().values()) {
                List<String> granted = lower(group.permissions());
                for (String member : group.players()) {
                    byName.computeIfAbsent(member.toLowerCase(Locale.ROOT), key -> new ArrayList<>()).add(granted);
                    byId.computeIfAbsent(member, key -> new ArrayList<>()).add(granted);
                }
            }
        }

        private static List<String> lower(List<String> values) {
            return values.stream().map(value -> value.toLowerCase(Locale.ROOT)).toList();
        }
    }
}
