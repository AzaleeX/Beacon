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

    static final String STAFF_CHAT = org.pnx.beacon.proxy.chat.ChatManager.STAFF_CHAT;

    private ChatCommands() {
    }

    static void register(BeaconProxy proxy, CommandManagerImpl commands) {
        // Who last wrote to whom, by name, so /r answers them on whichever server they are now.
        Map<String, String> lastPartner = new ConcurrentHashMap<>();
        // Forgotten when the player leaves the network, or the map would keep everyone who ever wrote.
        proxy.getEventManager().subscribe(null, org.pnx.beacon.api.event.player.DisconnectEvent.class,
                org.pnx.beacon.api.event.PostOrder.LAST, event -> {
                    if (!event.serverSwitch()) {
                        lastPartner.remove(key(event.player().getName()));
                    }
                });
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
                "/staffchat [message]", (source, args) -> {
                    if (args.length == 0) {
                        if (source instanceof Player) {
                            source.sendMessage(proxy.chat().toggleStaffMode(source.getName())
                                    ? "§bStaff chat mode is on: your chat goes to the staff. §7/sc to stop."
                                    : "§7Staff chat mode is off.");
                        } else {
                            source.sendMessage("§cUsage: /staffchat <message>");
                        }
                        return;
                    }
                    staff(proxy, source, join(args, 0));
                }), "sc");
        commands.register(null, "ignore", command(null, "Ignores (or stops ignoring) a player's private messages",
                "/ignore <player|list>", (source, args) -> ignore(proxy, source, args)));
        commands.register(null, "msgtoggle", command(null, "Turns private messages on or off", "/msgtoggle",
                (source, args) -> {
                    if (!(source instanceof Player)) {
                        source.sendMessage("Only players can use /msgtoggle.");
                        return;
                    }
                    source.sendMessage(proxy.chat().toggleMessages(source.getName())
                            ? "§aYou accept private messages again." : "§7You no longer accept private messages.");
                }), "togglemsg");
        commands.register(null, "socialspy", command("beacon.command.socialspy",
                "Shows the private messages of the network", "/socialspy", (source, args) -> {
                    if (!(source instanceof Player)) {
                        source.sendMessage("Only players can use /socialspy.");
                        return;
                    }
                    source.sendMessage(proxy.chat().toggleSpy(source.getName())
                            ? "§aSocial spy is on." : "§7Social spy is off.");
                }), "spy");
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
        if (source instanceof Player from) {
            var mute = proxy.chat().muteOf(from.getName());
            if (mute.isPresent()) {
                source.sendMessage(messages.get("muted", "reason", mute.get().reason(), "expires",
                        proxy.chat().expiry(mute.get())));
                return;
            }
            boolean staff = from.hasPermission("beacon.command.socialspy");
            if (!staff && proxy.chat().ignores(to.getName(), from.getName())) {
                source.sendMessage(messages.get("msg-ignored", "player", to.getName()));
                return;
            }
            if (!staff && !proxy.chat().acceptsMessages(to.getName())) {
                source.sendMessage(messages.get("msg-disabled", "player", to.getName()));
                return;
            }
            message = proxy.chat().filter(message);
        }
        to.sendMessage(messages.get("msg-received", "player", source.getName(), "server", serverOf(source),
                "message", message));
        source.sendMessage(messages.get("msg-sent", "player", to.getName(), "server", serverOf(to), "message", message));
        lastPartner.put(key(source.getName()), to.getName());
        lastPartner.put(key(to.getName()), source.getName());
        proxy.chat().spy(source.getName(), to.getName(), message);
    }

    private static void ignore(BeaconProxy proxy, CommandSource source, String[] args) {
        if (!(source instanceof Player player)) {
            source.sendMessage("Only players can use /ignore.");
            return;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
            var ignored = proxy.chat().ignored(player.getName());
            source.sendMessage(ignored.isEmpty() ? "§7You ignore nobody. §8(/ignore <player>)"
                    : "§7You ignore: §f" + String.join("§8, §f", ignored.stream().sorted().toList()));
            return;
        }
        String other = proxy.getPlayer(args[0]).map(Player::getName).orElse(args[0]);
        if (other.equalsIgnoreCase(player.getName())) {
            source.sendMessage("§cYou cannot ignore yourself.");
            return;
        }
        boolean ignoring;
        try {
            ignoring = proxy.chat().toggleIgnore(player.getName(), other);
        } catch (IllegalArgumentException e) {
            source.sendMessage("§cCannot ignore that: " + e.getMessage() + ".");
            return;
        }
        source.sendMessage(ignoring
                ? "§7You now ignore the private messages of §f" + other + "§7."
                : "§aYou no longer ignore §f" + other + "§a.");
    }

    private static void staff(BeaconProxy proxy, CommandSource source, String message) {
        proxy.chat().staffChat(source.getName(), serverOf(source), !(source instanceof Player), message);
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
