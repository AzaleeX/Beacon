package org.pnx.beacon.api.permission;

import org.pnx.beacon.api.player.Player;

/**
 * Decides which permissions players have. The default provider reads the {@code permissions} section of
 * the proxy config; plugins may replace it with {@code ProxyServer#setPermissionProvider}.
 */
@FunctionalInterface
public interface PermissionProvider {

    boolean hasPermission(Player player, String permission);
}
