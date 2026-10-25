package org.pnx.beacon.proxy.permission;

import org.pnx.beacon.api.permission.PermissionProvider;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * Permissions from the {@code permissions} section of the config: operators have every permission,
 * everyone has the {@code default} ones, and members of a group have the group's. An entry ending in {@code .*} grants everything below it.
 */
public final class ConfigPermissionProvider implements PermissionProvider {

    private final Supplier<BeaconConfig.Permissions> permissions;

    public ConfigPermissionProvider(Supplier<BeaconConfig.Permissions> permissions) {
        this.permissions = permissions;
    }

    @Override
    public boolean hasPermission(Player player, String permission) {
        BeaconConfig.Permissions config = permissions.get();
        for (String operator : config.operators()) {
            if (operator.equalsIgnoreCase(player.getName())
                    || (player.isAuthenticated() && operator.equals(player.getXuid()))) {
                return true;
            }
        }
        String wanted = permission.toLowerCase(Locale.ROOT);
        for (String granted : config.defaults()) {
            if (matches(granted.toLowerCase(Locale.ROOT), wanted)) {
                return true;
            }
        }
        for (BeaconConfig.Group group : config.groups().values()) {
            if (isMember(group, player)) {
                for (String granted : group.permissions()) {
                    if (matches(granted.toLowerCase(Locale.ROOT), wanted)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isMember(BeaconConfig.Group group, Player player) {
        for (String member : group.players()) {
            if (member.equalsIgnoreCase(player.getName()) || (player.isAuthenticated() && member.equals(player.getXuid()))) {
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
}
