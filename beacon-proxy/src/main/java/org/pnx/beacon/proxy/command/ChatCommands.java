package org.pnx.beacon.proxy.command;

import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.pnx.beacon.proxy.command.BuiltinCommands.command;

/**
 * Chat across the whole network: private messages between players of any server ({@code /msg}, {@code /r}) and
 * a staff channel ({@code /staffchat}) that reaches staff wherever they play.
 */
final class ChatCommands {

    static final String STAFF_CHAT = "beacon.command.staffchat";

    private ChatCommands() {
    }

    static void register(BeaconProxy proxy, CommandManagerImpl commands) {
        // Who last wrote to whom, by name, so /r answers them on whichever server they are now.
        Map<String, String> lastPartner = new ConcurrentHashMap<>();
        commands.register(null, "msg", command(null, "Sends a private message to a player on any server",
                "/msg <player> <message>", (source, args) -> {
                    if (args.length < 2) {
                        source.sendMessage("§cUsage: /msg <player> <message>");
                        return;
                    }
                    send(proxy, lastPartner, source, args[0], join(args, 1));
                }), "tell", "w", "whisper");
        commands.register(null, "r", command(null, "Answers the last private message", "/r <message>",
                (source, args) -> {
                    String partner = lastPartner.get(key(source.getName()));
                    if (partner == null) {
                        source.sendMessage(proxy.config().messages().get("msg-no-reply"));
                    } else if (args.length == 0) {
                        source.sendMessage("§cUsage: /r <message>");
                    } else {
                        send(proxy, lastPartner, source, partner, join(args, 0));
                    }
                }), "reply");
        commands.register(null, "staffchat", command(STAFF_CHAT, "Talks to the staff of the whole network",
                "/staffchat <message>", (source, args) -> {
                    if (args.length == 0) {
                        source.sendMessage("§cUsage: /staffchat <message>");
                        return;
                    }
                    staff(proxy, source, join(args, 0));
                }), "sc");
    }

    private static void send(BeaconProxy proxy, Map<String, String> lastPartner, CommandSource source, String name,
                             String message) {
        BeaconConfig.Messages messages = proxy.config().messages();
        Optional<Player> target = proxy.getPlayer(name);
        if (target.isEmpty()) {
            source.sendMessage(messages.get("msg-not-online", "player", name));
            return;
        }
        Player to = target.get();
        if (to.getName().equalsIgnoreCase(source.getName())) {
            source.sendMessage(messages.get("msg-self"));
            return;
        }
        to.sendMessage(messages.get("msg-received", "player", source.getName(), "server", serverOf(source),
                "message", message));
        source.sendMessage(messages.get("msg-sent", "player", to.getName(), "server", serverOf(to), "message", message));
        lastPartner.put(key(source.getName()), to.getName());
        lastPartner.put(key(to.getName()), source.getName());
    }

    private static void staff(BeaconProxy proxy, CommandSource source, String message) {
        String line = proxy.config().messages().get("staff-chat", "player", source.getName(), "server", serverOf(source),
                "message", message);
        for (Player player : proxy.getPlayers()) {
            if (player.hasPermission(STAFF_CHAT)) {
                player.sendMessage(line);
            }
        }
        if (source instanceof Player) {
            proxy.getConsole().sendMessage(line);
        } else {
            source.sendMessage(line);
        }
    }

    private static String serverOf(CommandSource source) {
        return source instanceof Player player
                ? player.getCurrentServer().map(BackendServer::getName).orElse("-")
                : "console";
    }

    private static String join(String[] args, int from) {
        return String.join(" ", Arrays.copyOfRange(args, from, args.length));
    }

    private static String key(String name) {
        return name.toLowerCase(java.util.Locale.ROOT);
    }
}
