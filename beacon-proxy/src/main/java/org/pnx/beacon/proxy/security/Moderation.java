package org.pnx.beacon.proxy.security;

import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.util.Durations;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Network bans, shared by the commands and the REST API. */
public final class Moderation {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    /** What a ban did. */
    public record Outcome(Firewall.Ban ban, List<String> disconnected) {
    }

    private Moderation() {
    }

    /**
     * Bans {@code target}, an address, a range or a player name, and disconnects the players it covers.
     *
     * @param duration null for a permanent ban
     */
    public static Outcome ban(BeaconProxy proxy, String target, Duration duration, String reason, String by) {
        Firewall firewall = proxy.firewall();
        Optional<IpRange> range = IpRange.parse(target);
        Firewall.Ban ban;
        if (range.isPresent()) {
            ban = firewall.banAddress(range.get(), duration, reason, by, false);
        } else {
            Optional<Player> online = proxy.getPlayer(target);
            String xuid = online.filter(Player::isAuthenticated).map(Player::getXuid).orElse(null);
            ban = firewall.banPlayer(online.map(Player::getName).orElse(target), xuid, duration, reason, by);
        }
        List<String> disconnected = disconnectCovered(proxy, ban);
        proxy.publish("ban", Map.of("target", ban.target(), "type", ban.type().name().toLowerCase(),
                "reason", ban.reason(), "expires", ban.expiresAt(), "by", ban.by()));
        return new Outcome(ban, disconnected);
    }

    /** Disconnects the players on this proxy a ban covers; returns their names. */
    public static List<String> disconnectCovered(BeaconProxy proxy, Firewall.Ban ban) {
        Optional<IpRange> range = ban.type() == Firewall.Type.ADDRESS ? IpRange.parse(ban.target()) : Optional.empty();
        List<Player> covered = proxy.getPlayers().stream().filter(player -> range.isPresent()
                ? player.getAddress().getAddress() != null && range.get().contains(player.getAddress().getAddress())
                : player.getName().equalsIgnoreCase(ban.target())
                || (ban.xuid() != null && !ban.xuid().isEmpty() && ban.xuid().equals(player.getXuid())))
                .toList();
        String message = banMessage(proxy.config().messages(), ban);
        covered.forEach(player -> player.disconnect(message));
        return covered.stream().map(Player::getName).toList();
    }

    /** The disconnect screen of a banned player. */
    public static String banMessage(BeaconConfig.Messages messages, Firewall.Ban ban) {
        return messages.get("banned", "reason", ban.reason(), "expires", expiry(ban));
    }

    /** {@code never}, or the date and the time left. */
    public static String expiry(Firewall.Ban ban) {
        if (ban.isPermanent()) {
            return "never";
        }
        Duration left = Duration.ofMillis(ban.expiresAt() - System.currentTimeMillis());
        return DATE.format(Instant.ofEpochMilli(ban.expiresAt())) + " (" + Durations.format(left) + ")";
    }
}
