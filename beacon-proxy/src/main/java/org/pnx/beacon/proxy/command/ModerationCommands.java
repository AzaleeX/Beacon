package org.pnx.beacon.proxy.command;

import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.security.Firewall;
import org.pnx.beacon.proxy.security.IpRange;
import org.pnx.beacon.proxy.security.Moderation;
import org.pnx.beacon.proxy.util.Durations;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.pnx.beacon.proxy.command.BuiltinCommands.command;

/** Network bans and the firewall: /gban, /gunban, /banlist, /firewall. */
final class ModerationCommands {

    private static final int PAGE_SIZE = 10;

    private ModerationCommands() {
    }

    static void register(BeaconProxy proxy, CommandManagerImpl commands) {
        commands.register(null, "gban", command("beacon.command.ban",
                "Bans a player, an address or a range from the network", "/gban <target> [duration] [reason]",
                (source, args) -> ban(proxy, source, args)));
        commands.register(null, "gunban", command("beacon.command.ban", "Lifts a network ban", "/gunban <target>",
                (source, args) -> unban(proxy, source, args)));
        commands.register(null, "banlist", command("beacon.command.ban", "Lists network bans", "/banlist [page]",
                (source, args) -> banlist(proxy, source, args)));
        commands.register(null, "gmute", command("beacon.command.mute", "Mutes a player on the whole network",
                "/gmute <player> [duration] [reason]", (source, args) -> mute(proxy, source, args)));
        commands.register(null, "gunmute", command("beacon.command.mute", "Lets a muted player chat again",
                "/gunmute <player>", (source, args) -> {
                    if (args.length == 0) {
                        source.sendMessage("§cUsage: /gunmute <player>");
                        return;
                    }
                    boolean lifted = proxy.chat().unmute(args[0]);
                    source.sendMessage(lifted ? "§aUnmuted §f" + args[0] : "§c" + args[0] + " is not muted.");
                    if (lifted) {
                        proxy.getPlayer(args[0]).ifPresent(player ->
                                player.sendMessage(proxy.config().messages().get("unmuted-notice")));
                    }
                }));
        commands.register(null, "mutelist", command("beacon.command.mute", "Lists network mutes", "/mutelist",
                (source, args) -> {
                    var mutes = proxy.chat().mutes();
                    if (mutes.isEmpty()) {
                        source.sendMessage("§7Nobody is muted.");
                        return;
                    }
                    StringBuilder out = new StringBuilder("§b§lMutes §r§8(" + mutes.size() + ")");
                    mutes.forEach(mute -> out.append("\n §8» §c").append(mute.name()).append(" §8- §7").append(mute.reason())
                            .append(" §8- §7expires §f").append(proxy.chat().expiry(mute)).append(" §8- by ").append(mute.by()));
                    source.sendMessage(out.toString());
                }), "mutes");
        commands.register(null, "firewall", command("beacon.command.firewall",
                "Firewall status, allow list, address checks, attack mode",
                "/firewall [status|allow|disallow|check|geo|attack] [address|on|off]",
                (source, args) -> firewall(proxy, source, args)));
    }

    private static void ban(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length == 0) {
            source.sendMessage("§cUsage: /gban <player|ip|range> [30m|12h|7d|perm] [reason]");
            return;
        }
        int reasonStart = 1;
        Duration duration = null;
        if (args.length > 1) {
            if (Durations.isPermanent(args[1])) {
                reasonStart = 2;
            } else {
                Optional<Duration> parsed = Durations.parse(args[1]);
                if (parsed.isPresent()) {
                    duration = parsed.get();
                    reasonStart = 2;
                } else if (Durations.looksLikeDuration(args[1])) {
                    source.sendMessage("§c" + args[1] + " is not a duration. Use 30m, 12h, 7d, 1h30m or perm.");
                    return;
                }
            }
        }
        String reason = args.length > reasonStart
                ? String.join(" ", Arrays.copyOfRange(args, reasonStart, args.length)) : "Banned by an operator";
        Moderation.Outcome outcome = Moderation.ban(proxy, args[0], duration, reason, source.getName());
        Firewall.Ban ban = outcome.ban();
        source.sendMessage("§aBanned §f" + ban.target() + " §8(" + (ban.isPermanent() ? "permanent" : "for "
                + Durations.format(duration)) + ") §8- §7" + reason
                + (outcome.disconnected().isEmpty() ? "" : "\n§7Disconnected: §f" + String.join(", ", outcome.disconnected())));
    }

    private static void mute(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length == 0) {
            source.sendMessage("§cUsage: /gmute <player> [30m|12h|7d|perm] [reason]");
            return;
        }
        int reasonStart = 1;
        Duration duration = null;
        if (args.length > 1) {
            if (Durations.isPermanent(args[1])) {
                reasonStart = 2;
            } else {
                Optional<Duration> parsed = Durations.parse(args[1]);
                if (parsed.isPresent()) {
                    duration = parsed.get();
                    reasonStart = 2;
                } else if (Durations.looksLikeDuration(args[1])) {
                    source.sendMessage("§c" + args[1] + " is not a duration. Use 30m, 12h, 7d, 1h30m or perm.");
                    return;
                }
            }
        }
        String reason = args.length > reasonStart
                ? String.join(" ", Arrays.copyOfRange(args, reasonStart, args.length)) : "Muted by an operator";
        String name = proxy.getPlayer(args[0]).map(org.pnx.beacon.api.player.Player::getName).orElse(args[0]);
        var mute = proxy.chat().mute(name, duration, reason, source.getName());
        String expires = proxy.chat().expiry(mute);
        source.sendMessage("§aMuted §f" + name + " §8(" + (mute.isPermanent() ? "permanent" : "for "
                + Durations.format(duration)) + ") §8- §7" + reason);
        proxy.getPlayer(name).ifPresent(player -> player.sendMessage(proxy.config().messages().get("muted-notice",
                "by", source.getName(), "reason", reason, "expires", expires)));
    }

    private static void unban(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length == 0) {
            source.sendMessage("§cUsage: /gunban <player|ip|range>");
            return;
        }
        source.sendMessage(proxy.firewall().unban(args[0])
                ? "§aLifted the ban on §f" + args[0] : "§cNo ban for " + args[0] + ".");
    }

    private static void banlist(BeaconProxy proxy, CommandSource source, String[] args) {
        List<Firewall.Ban> bans = proxy.firewall().bans();
        if (bans.isEmpty()) {
            source.sendMessage("§7Nobody is banned.");
            return;
        }
        int pages = (bans.size() + PAGE_SIZE - 1) / PAGE_SIZE;
        int page = 1;
        if (args.length > 0) {
            try {
                page = Math.max(1, Math.min(pages, Integer.parseInt(args[0])));
            } catch (NumberFormatException e) {
                source.sendMessage("§cUsage: /banlist [page]");
                return;
            }
        }
        StringBuilder out = new StringBuilder("§b§lBans §r§8(" + bans.size() + ", page " + page + "/" + pages + ")");
        for (Firewall.Ban ban : bans.subList((page - 1) * PAGE_SIZE, Math.min(bans.size(), page * PAGE_SIZE))) {
            out.append("\n §8» §c").append(ban.target())
                    .append(" §8").append(ban.type() == Firewall.Type.ADDRESS ? "address" : "player")
                    .append(ban.automatic() ? " auto" : "")
                    .append(" §8- §7").append(ban.reason())
                    .append(" §8- §7expires §f").append(Moderation.expiry(ban))
                    .append(" §8- by ").append(ban.by());
        }
        source.sendMessage(out.toString());
    }

    private static void firewall(BeaconProxy proxy, CommandSource source, String[] args) {
        Firewall firewall = proxy.firewall();
        String action = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "status" -> {
                BeaconConfig.Firewall settings = proxy.config().firewall();
                long automatic = firewall.bans().stream().filter(Firewall.Ban::automatic).count();
                List<IpRange> allowed = firewall.allowList();
                source.sendMessage(String.join("\n",
                        "§b§lFirewall",
                        " §8» §bWhitelist mode " + (settings.whitelistMode() ? "§aon" : "§8off")
                                + " §8(" + allowed.size() + " allowed range(s))",
                        " §8» §bAuto-ban " + (settings.autoBan()
                                ? "§aon §8(" + settings.violations() + " hits in " + settings.windowSeconds() + " s, banned "
                                + Durations.format(Duration.ofSeconds(settings.banSeconds())) + ")" : "§8off"),
                        " §8» §bBans §f" + firewall.bans().size() + " §8(" + automatic + " automatic)",
                        " §8» §bGeoIP §f" + (proxy.shield().hasCountries() ? "countries" : "§8no countries") + " §8/ §f"
                                + (proxy.shield().hasAsns() ? "ASN" : "§8no ASN") + "   §7Blocklists §f"
                                + proxy.shield().blocklistSize() + " range(s)",
                        " §8» §bAttack mode " + (proxy.shield().antiBot().isUnderAttack() ? "§con" : "§aoff"),
                        allowed.isEmpty() ? " §8» §bAllow list §8empty"
                                : " §8» §bAllow list §f" + String.join("§8, §f", allowed.stream().map(IpRange::toString).toList())));
            }
            case "allow", "disallow" -> {
                Optional<IpRange> range = args.length > 1 ? IpRange.parse(args[1]) : Optional.empty();
                if (range.isEmpty()) {
                    source.sendMessage("§cUsage: /firewall " + action + " <ip|range>");
                    return;
                }
                boolean changed = action.equals("allow") ? firewall.allow(range.get()) : firewall.disallow(range.get());
                source.sendMessage(changed
                        ? "§a" + (action.equals("allow") ? "Allowed §f" : "Removed from the allow list: §f") + range.get()
                        : "§7Nothing changed for " + range.get() + ".");
            }
            case "check" -> {
                Optional<InetAddress> address = args.length > 1 ? literal(args[1]) : Optional.empty();
                if (address.isEmpty()) {
                    source.sendMessage("§cUsage: /firewall check <ip>");
                    return;
                }
                Optional<Firewall.Ban> ban = firewall.findBan(address.get());
                boolean allowed = !proxy.config().firewall().whitelistMode() || firewall.isAllowed(address.get());
                source.sendMessage(ban.map(found -> "§c" + args[1] + " is banned §8(" + found.target() + ") §8- §7"
                                + found.reason() + " §8- §7expires §f" + Moderation.expiry(found))
                        .orElse(allowed ? "§a" + args[1] + " can connect." : "§c" + args[1] + " is not on the allow list."));
            }
            case "geo" -> {
                Optional<InetAddress> address = args.length > 1 ? literal(args[1]) : Optional.empty();
                source.sendMessage(address.isEmpty() ? "§cUsage: /firewall geo <ip>"
                        : "§7" + args[1] + ": §f" + proxy.shield().describe(address.get()));
            }
            case "attack" -> {
                if (args.length < 2 || !(args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off"))) {
                    source.sendMessage("§cUsage: /firewall attack on|off");
                    return;
                }
                boolean on = args[1].equalsIgnoreCase("on");
                proxy.shield().antiBot().setForced(on);
                source.sendMessage(on ? "§cAttack mode is on: only known players can join."
                        : "§aAttack mode is off.");
            }
            default -> source.sendMessage("§cUsage: /firewall [status|allow|disallow|check|geo|attack] [address|on|off]");
        }
    }

    /** A literal address, never a DNS lookup. */
    private static Optional<InetAddress> literal(String text) {
        Optional<IpRange> range = IpRange.parse(text);
        if (range.isEmpty() || text.contains("/")) {
            return Optional.empty();
        }
        try {
            return Optional.of(InetAddress.getByAddress(range.get().network()));
        } catch (UnknownHostException e) {
            return Optional.empty();
        }
    }
}
