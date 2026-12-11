package org.pnx.beacon.proxy.command;

import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.util.Durations;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.pnx.beacon.proxy.command.BuiltinCommands.command;

/**
 * Network tools for players and staff: {@code /ping}, {@code /goto}, {@code /pull}, {@code /pinfo},
 * {@code /kickall}, {@code /clearchat}, {@code /alerttitle} and {@code /uptime}.
 */
final class NetworkCommands {

    /** Lines pushed to clear a chat window: the Bedrock chat keeps about a hundred. */
    private static final int CLEAR_LINES = 100;

    private NetworkCommands() {
    }

    static void register(BeaconProxy proxy, CommandManagerImpl commands) {
        commands.register(null, "ping", command(null, "Shows your latency to the network, or a player's",
                "/ping [player]", (source, args) -> ping(proxy, source, args)), "latency");
        commands.register(null, "goto", command("beacon.command.goto", "Joins the server a player is on",
                "/goto <player>", (source, args) -> goTo(proxy, source, args)), "stp");
        commands.register(null, "pull", command("beacon.command.send", "Brings a player to your server",
                "/pull <player>", (source, args) -> pull(proxy, source, args)), "bring");
        commands.register(null, "pinfo", command("beacon.command.pinfo", "Shows everything Beacon knows about a player",
                "/pinfo <player>", (source, args) -> info(proxy, source, args)), "whois");
        commands.register(null, "kickall", command("beacon.command.kick", "Disconnects every player, or a server's",
                "/kickall [server] [reason]", (source, args) -> kickAll(proxy, source, args)));
        commands.register(null, "clearchat", command("beacon.command.clearchat",
                "Clears the chat of every player, or of a server's", "/clearchat [server]",
                (source, args) -> clearChat(proxy, source, args)), "cc");
        commands.register(null, "alerttitle", command("beacon.command.alert",
                "Shows a title on every screen", "/alerttitle <title> [| subtitle]",
                (source, args) -> alertTitle(proxy, source, args)));
        commands.register(null, "uptime", command(null, "Shows for how long the proxy has been running", "/uptime",
                (source, args) -> source.sendMessage("§7Beacon has been up for §f" + Durations.format(proxy.getUptime())
                        + "§7, §f" + proxy.getPlayerCount() + " §7player(s) online.")));
    }

    private static void ping(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length == 0) {
            if (source instanceof Player player) {
                source.sendMessage("§7Your latency: " + color(player.getPing()) + player.getPing() + " ms");
            } else {
                source.sendMessage("§cUsage: /ping <player>");
            }
            return;
        }
        proxy.getPlayer(args[0]).ifPresentOrElse(
                player -> source.sendMessage("§7Latency of §f" + player.getName() + "§7: " + color(player.getPing())
                        + player.getPing() + " ms"),
                () -> source.sendMessage(proxy.config().messages().get("msg-not-online", "player", args[0])));
    }

    private static String color(long ping) {
        return ping < 80 ? "§a" : ping < 200 ? "§e" : "§c";
    }

    private static void goTo(BeaconProxy proxy, CommandSource source, String[] args) {
        if (!(source instanceof Player self)) {
            source.sendMessage("Only players can use /goto.");
            return;
        }
        if (args.length == 0) {
            source.sendMessage("§cUsage: /goto <player>");
            return;
        }
        Optional<Player> target = proxy.getPlayer(args[0]);
        Optional<BackendServer> server = target.flatMap(Player::getCurrentServer);
        if (server.isEmpty()) {
            source.sendMessage(proxy.config().messages().get("msg-not-online", "player", args[0]));
            return;
        }
        BuiltinCommands.switchTo(proxy, self, server.get(), self);
    }

    private static void pull(BeaconProxy proxy, CommandSource source, String[] args) {
        if (!(source instanceof Player self) || self.getCurrentServer().isEmpty()) {
            source.sendMessage("§cYou must be on a server to bring someone to it.");
            return;
        }
        if (args.length == 0) {
            source.sendMessage("§cUsage: /pull <player>");
            return;
        }
        Optional<Player> target = proxy.getPlayer(args[0]);
        if (target.isEmpty()) {
            source.sendMessage(proxy.config().messages().get("msg-not-online", "player", args[0]));
            return;
        }
        BackendServer server = self.getCurrentServer().get();
        source.sendMessage("§7Bringing §f" + target.get().getName() + " §7to §6" + server.getName());
        BuiltinCommands.connect(proxy, target.get(), server, source);
    }

    private static void info(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length == 0) {
            source.sendMessage("§cUsage: /pinfo <player>");
            return;
        }
        Optional<Player> found = proxy.getPlayer(args[0]);
        if (found.isEmpty()) {
            source.sendMessage(proxy.config().messages().get("msg-not-online", "player", args[0]));
            return;
        }
        Player player = found.get();
        String mute = proxy.chat().muteOf(player.getName())
                .map(m -> "§cmuted §8(" + m.reason() + ", expires " + proxy.chat().expiry(m) + ")").orElse("§ano");
        source.sendMessage(String.join("\n",
                "§b§l" + player.getName() + " §r§8" + (player.isAuthenticated() ? "(Xbox Live)" : "(offline)"),
                " §8» §7Server §6" + player.getCurrentServer().map(BackendServer::getName).orElse("-")
                        + "   §7Ping " + color(player.getPing()) + player.getPing() + " ms",
                " §8» §7Address §f" + player.getAddress().getAddress().getHostAddress() + "§8:" + player.getAddress().getPort()
                        + "   §7Joined through §f" + joinAddress(player.getJoinAddress()),
                " §8» §7Device §f" + player.getDeviceOs() + "   §7Version §f" + player.getMinecraftVersion()
                        + " §8(protocol " + player.getProtocolVersion() + ")",
                " §8» §7XUID §f" + (player.getXuid() == null || player.getXuid().isEmpty() ? "-" : player.getXuid())
                        + "   §7UUID §f" + player.getUniqueId(),
                " §8» §7Muted " + mute));
    }

    /** The address a player typed, without the NetherNet signaling URL around it. */
    static String joinAddress(String raw) {
        if (raw == null || raw.isBlank()) {
            return "-";
        }
        String address = raw.replaceFirst("^[a-zA-Z][a-zA-Z0-9+.-]*://", "");
        int slash = address.indexOf('/');
        if (slash >= 0) {
            address = address.substring(0, slash);
        }
        // NetherNet clients repeat the port: host:19132:19132.
        return address.replaceFirst("(:\\d+)\\1$", "$1");
    }

    private static void kickAll(BeaconProxy proxy, CommandSource source, String[] args) {
        Optional<BackendServer> server = args.length > 0 ? proxy.getServer(args[0]) : Optional.empty();
        int reasonStart = server.isPresent() ? 1 : 0;
        String reason = args.length > reasonStart
                ? String.join(" ", Arrays.copyOfRange(args, reasonStart, args.length)) : "Kicked from the network";
        List<Player> players = server.map(target -> List.copyOf(target.getPlayers()))
                .orElseGet(() -> List.copyOf(proxy.getPlayers()));
        int kicked = 0;
        for (Player player : players) {
            // Staff running the command stays.
            if (player.getName().equalsIgnoreCase(source.getName()) || player.hasPermission("beacon.kickall.exempt")) {
                continue;
            }
            player.disconnect(reason);
            kicked++;
        }
        source.sendMessage("§7Kicked §f" + kicked + " §7player(s)" + server.map(s -> " from §6" + s.getName()).orElse("") + ".");
    }

    private static void clearChat(BeaconProxy proxy, CommandSource source, String[] args) {
        Optional<BackendServer> server = args.length > 0 ? proxy.getServer(args[0]) : Optional.empty();
        if (args.length > 0 && server.isEmpty()) {
            source.sendMessage(proxy.config().messages().get("unknown-server", "server", args[0]));
            return;
        }
        String blank = " \n".repeat(CLEAR_LINES) + "§7The chat was cleared by §f" + source.getName() + "§7.";
        var players = server.map(target -> List.copyOf(target.getPlayers()))
                .orElseGet(() -> List.copyOf(proxy.getPlayers()));
        players.forEach(player -> player.sendMessage(blank));
        if (!(source instanceof Player)) {
            source.sendMessage("§7Cleared the chat of " + players.size() + " player(s).");
        }
    }

    private static void alertTitle(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length == 0) {
            source.sendMessage("§cUsage: /alerttitle <title> [| subtitle]");
            return;
        }
        String line = String.join(" ", args);
        int bar = line.indexOf('|');
        String title = (bar < 0 ? line : line.substring(0, bar)).trim();
        String subtitle = bar < 0 ? "" : line.substring(bar + 1).trim();
        proxy.getPlayers().forEach(player -> player.sendTitle(title, subtitle, 10, 70, 20));
        source.sendMessage("§7Title shown to §f" + proxy.getPlayerCount() + " §7player(s).");
    }
}
