package org.pnx.beacon.proxy.command;

import org.pnx.beacon.api.command.Command;
import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.api.player.ConnectResult;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.config.ConfigException;
import org.pnx.beacon.proxy.link.PairingManager;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.pnx.beacon.proxy.session.ProxiedPlayer;
import org.pnx.beacon.proxy.util.Durations;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Commands that ship with Beacon. Names avoid the ones PowerNukkitX uses ({@code kick}, {@code list},
 * {@code stop}...): players run proxy commands from the game chat, and a proxy command shadows the server
 * command of the same name for anyone allowed to use it.
 */
public final class BuiltinCommands {

    private BuiltinCommands() {
    }

    public static void register(BeaconProxy proxy, CommandManagerImpl commands) {
        commands.register(null, "beacon", command("beacon.command.info", "Shows the proxy version and status", "/beacon",
                (source, args) -> info(proxy, source)));
        commands.register(null, "server", command("beacon.command.server", "Lists servers or moves you to one",
                "/server [server]", (source, args) -> server(proxy, source, args)));
        commands.register(null, "hub", command("beacon.command.hub", "Moves you back to the lobby", "/hub",
                (source, args) -> hub(proxy, source)), "lobby");
        commands.register(null, "glist", command("beacon.command.glist", "Lists players on every server, or one",
                "/glist [server]", (source, args) -> glist(proxy, source, args)));
        commands.register(null, "send", command("beacon.command.send", "Moves players to a server",
                "/send <player|all|current> <server>", (source, args) -> send(proxy, source, args)));
        commands.register(null, "find", command("beacon.command.find", "Shows which server a player is on",
                "/find <player>", (source, args) -> find(proxy, source, args)));
        commands.register(null, "gkick", command("beacon.command.kick", "Disconnects a player from the network",
                "/gkick <player> [reason]", (source, args) -> kick(proxy, source, args)));
        commands.register(null, "alert", command("beacon.command.alert", "Broadcasts a message to every player",
                "/alert <message>", (source, args) -> alert(proxy, source, args)));
        commands.register(null, "servers", command("beacon.command.servers", "Shows the health of every server",
                "/servers", (source, args) -> servers(proxy, source)));
        commands.register(null, "breload", command("beacon.command.reload", "Reloads config.yml", "/breload",
                (source, args) -> reload(proxy, source)));
        commands.register(null, "restart", command("beacon.command.restart",
                "Restarts the proxy completely (config, network, plugins)", "/restart [reason]",
                (source, args) -> restart(proxy, source, args)), "brestart");
        commands.register(null, "end", command("beacon.command.end", "Stops the proxy", "/end",
                (source, args) -> proxy.shutdown("Stopped by " + source.getName())));
        commands.register(null, "scale", command("beacon.command.scale", "Auto scaling status, or start/stop a server",
                "/scale [group] [up|down]", (source, args) -> scale(proxy, source, args)));
        commands.register(null, "proxies", command("beacon.command.proxies", "Lists the proxies of the cluster",
                "/proxies", (source, args) -> proxies(proxy, source)));
        commands.register(null, "queue", command("beacon.command.queue", "Shows your place in a queue, or leaves it",
                "/queue [leave]", (source, args) -> queue(proxy, source, args)));
        commands.register(null, "sendcmd", command("beacon.command.sendcmd",
                "Runs a console command on a linked server", "/sendcmd <server|all> <command>",
                (source, args) -> sendCommand(proxy, source, args)));
        commands.register(null, "help", command("beacon.command.help", "Lists proxy commands", "/help",
                (source, args) -> help(proxy, source)));
        commands.register(null, "pair", command("beacon.command.pair",
                "Decides pairing requests of servers without a shared secret", "/pair [accept|deny <id>]",
                (source, args) -> pair(proxy, source, args)));
        ModerationCommands.register(proxy, commands);
        AccountCommands.register(proxy, commands);
        MaintenanceCommand.register(proxy, commands);
        ChatCommands.register(proxy, commands);
        NetworkCommands.register(proxy, commands);
    }

    interface Executor {
        void run(CommandSource source, String[] args);
    }

    static Command command(String permission, String description, String usage, Executor executor) {
        return new Command() {
            @Override
            public void execute(CommandSource source, String[] args) {
                executor.run(source, args);
            }

            @Override
            public String permission() {
                return permission;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public String usage() {
                return usage;
            }
        };
    }

    private static void pair(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length == 2 && args[0].equalsIgnoreCase("accept")) {
            source.sendMessage(proxy.pairing().accept(args[1])
                    ? "§aPairing request §f" + args[1] + " §aaccepted. The server is linked as soon as it answers."
                    : "§cNo pairing request §f" + args[1] + "§c. A request waits 30 seconds at most.");
            return;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("deny")) {
            source.sendMessage(proxy.pairing().deny(args[1])
                    ? "§ePairing request §f" + args[1] + " §edenied."
                    : "§cNo pairing request §f" + args[1] + "§c. A request waits 30 seconds at most.");
            return;
        }
        List<PairingManager.PendingRequest> requests = List.copyOf(proxy.pairing().pendingRequests());
        if (requests.isEmpty()) {
            source.sendMessage("§aNo pending pairing request.");
            return;
        }
        StringBuilder out = new StringBuilder("§b§lPairing requests §r§f").append(requests.size());
        for (var request : requests) {
            out.append("\n §8» §fid §b").append(request.id())
                    .append(" §8· §f").append(request.address()).append(":").append(request.port())
                    .append(" §8· §b").append(request.ageSeconds()).append("s old");
            if (request.software() != null && !request.software().isBlank()) {
                out.append(" §8· §7").append(request.software());
            }
        }
        out.append("\n§8» Answer with §f/pair accept <id> §8or §f/pair deny <id>");
        source.sendMessage(out.toString());
    }

    private static void info(BeaconProxy proxy, CommandSource source) {
        BeaconConfig config = proxy.config();
        long online = proxy.servers().all().stream().filter(server -> server.getStatus().isAvailable()).count();
        String maintenance = proxy.maintenance().isNetwork() ? "§cnetwork"
                : proxy.maintenance().servers().isEmpty() ? "§aoff" : "§e" + String.join(", ", proxy.maintenance().servers());
        source.sendMessage(String.join("\n",
                "§b§lBeacon §r§f" + proxy.getVersion() + " §8· §7up " + Durations.format(proxy.getUptime()),
                "§7Players §f" + proxy.getPlayerCount() + "§8/§f" + config.listener().maxPlayers()
                        + "   §7Servers §a" + online + "§8/§f" + proxy.servers().all().size() + " §7online",
                "§7Bedrock §f" + proxy.codecs().latest().getMinecraftVersion() + " §8(protocol "
                        + proxy.codecs().latest().getProtocolVersion() + ") §8· §7" + proxy.transport().name() + " transport",
                "§7Maintenance " + maintenance + "   §7Bans §f" + proxy.firewall().bans().size()
                        + "   §7REST API " + (config.api().enabled() ? "§a" + config.api().host() + ":" + config.api().port() : "§8off"),
                health(proxy)));
    }

    /** Memory and network threads of the proxy, colored by how worrying they are. */
    static String health(BeaconProxy proxy) {
        Runtime runtime = Runtime.getRuntime();
        long used = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024);
        long max = runtime.maxMemory() / (1024 * 1024);
        long lag = proxy.watchdog().currentLagMillis();
        long stalls = proxy.watchdog().stalls();
        String memoryColor = used * 100 >= max * 90 ? "§c" : used * 100 >= max * 70 ? "§e" : "§a";
        String lagColor = lag >= 500 ? "§c" : lag >= 50 ? "§e" : "§a";
        return "§7Memory " + memoryColor + used + "§8/§f" + max + " MB   §7Network delay " + lagColor + lag + " ms"
                + (stalls > 0 ? "   §cStalls " + stalls : "");
    }

    private static void server(BeaconProxy proxy, CommandSource source, String[] args) {
        BeaconConfig.Messages messages = proxy.config().messages();
        if (args.length == 0) {
            String current = source instanceof Player player
                    ? player.getCurrentServer().map(BackendServer::getName).orElse("-") : "-";
            String list = proxy.getServers().stream()
                    .filter(server -> !server.getInfo().restricted() || source.hasPermission(serverPermission(server)))
                    .map(server -> (server.getStatus().isAvailable() ? "§a" : "§c") + server.getName()
                            + "§7(" + server.getPlayers().size() + ")")
                    .collect(Collectors.joining("§7, "));
            source.sendMessage("§7You are on §6" + current + "§7. Servers: " + list);
            return;
        }
        if (!(source instanceof Player player)) {
            source.sendMessage("Use /send <player> <server> from the console.");
            return;
        }
        if (proxy.config().isGroup(args[0])) {
            Optional<BackendServerImpl> best = best(proxy, player, args[0]);
            if (best.isEmpty()) {
                player.sendMessage(messages.get("no-server-available"));
            } else {
                switchTo(proxy, player, best.get(), player);
            }
            return;
        }
        Optional<BackendServerImpl> target = proxy.servers().get(args[0]);
        if (target.isEmpty()) {
            player.sendMessage(messages.get("unknown-server", "server", args[0])
                    + suggestion(proxy, args[0]).map(name -> " §7Did you mean §6" + name + "§7?").orElse(""));
            return;
        }
        switchTo(proxy, player, target.get(), player);
    }

    /**
     * A player asking to go to {@code target} (/server, /goto): access, maintenance, the switch cooldown,
     * then the move or the queue.
     */
    static void switchTo(BeaconProxy proxy, Player player, BackendServer server, CommandSource feedback) {
        BeaconConfig.Messages messages = proxy.config().messages();
        Optional<BackendServerImpl> found = proxy.servers().get(server.getName());
        if (found.isEmpty()) {
            feedback.sendMessage(messages.get("unknown-server", "server", server.getName()));
            return;
        }
        BackendServerImpl target = found.get();
        if (player.getCurrentServer().map(current -> current.getName().equalsIgnoreCase(target.getName())).orElse(false)) {
            feedback.sendMessage(messages.get("already-connected", "server", target.getName()));
            return;
        }
        if (target.getInfo().restricted() && !player.hasPermission(serverPermission(target))) {
            feedback.sendMessage(messages.get("no-permission"));
            return;
        }
        if (!proxy.maintenance().isOpen(target.getName(), player)) {
            feedback.sendMessage(messages.get("maintenance-server", "server", target.getName()));
            return;
        }
        Optional<Long> wait = proxy.chat().switchCooldown(player);
        if (wait.isPresent()) {
            feedback.sendMessage(messages.get("switch-cooldown", "seconds", Long.toString(wait.get())));
            return;
        }
        connectOrQueue(proxy, player, target);
    }

    /** Moves the player, or puts them in the server's queue when it is full. */
    private static void connectOrQueue(BeaconProxy proxy, Player player, BackendServerImpl target) {
        boolean already = player.getCurrentServer().map(current -> current.getName().equalsIgnoreCase(target.getName())).orElse(false);
        if (!already && proxy.queue().mustQueue(player, target)) {
            int position = proxy.queue().join(player, target);
            player.sendMessage(proxy.config().messages().get("queue-joined", "server", target.getName(),
                    "position", Integer.toString(position)));
            return;
        }
        proxy.queue().leave(player);
        connect(proxy, player, target, player);
    }

    /** The server of a group (or the server itself) {@code player} should go to, other than their current one. */
    private static Optional<BackendServerImpl> best(BeaconProxy proxy, Player player, String name) {
        if (!(player instanceof ProxiedPlayer proxied)) {
            return Optional.empty();
        }
        String current = player.getCurrentServer().map(BackendServer::getName).orElse("");
        return proxied.route(List.of(name)).stream()
                .filter(server -> server.getStatus().isAvailable() && !server.getName().equalsIgnoreCase(current))
                .findFirst();
    }

    private static void hub(BeaconProxy proxy, CommandSource source) {
        if (!(source instanceof Player player)) {
            source.sendMessage("Only players can use /hub.");
            return;
        }
        String current = player.getCurrentServer().map(BackendServer::getName).orElse("");
        Optional<BackendServerImpl> lobby = player instanceof ProxiedPlayer proxied
                ? proxied.route(proxy.config().tryServers()).stream()
                .filter(server -> server.getStatus().isAvailable() && !server.getName().equalsIgnoreCase(current))
                .findFirst()
                : Optional.empty();
        if (lobby.isEmpty()) {
            player.sendMessage(proxy.config().messages().get(
                    current.isEmpty() ? "no-server-available" : "already-connected", "server", current));
            return;
        }
        Optional<Long> wait = proxy.chat().switchCooldown(player);
        if (wait.isPresent()) {
            player.sendMessage(proxy.config().messages().get("switch-cooldown", "seconds", Long.toString(wait.get())));
            return;
        }
        connect(proxy, player, lobby.get(), player);
    }

    /** Moves {@code player} and reports the outcome to {@code feedback}. */
    static void connect(BeaconProxy proxy, Player player, BackendServer target, CommandSource feedback) {
        BeaconConfig.Messages messages = proxy.config().messages();
        player.sendMessage(messages.get("connecting", "server", target.getName()));
        player.connect(target).thenAccept(result -> {
            String message = switch (result.status()) {
                case SUCCESS -> null;
                case ALREADY_CONNECTED -> messages.get("already-connected", "server", target.getName());
                case SERVER_UNREACHABLE -> messages.get("server-unreachable", "server", target.getName());
                case IN_PROGRESS -> "§cYou are already switching servers.";
                case CANCELLED -> "§cYou cannot join " + target.getName() + " right now.";
                case PLAYER_DISCONNECTED -> null;
            };
            if (message != null) {
                feedback.sendMessage(feedback == player ? message : player.getName() + ": " + message);
            }
        });
    }

    private static void glist(BeaconProxy proxy, CommandSource source, String[] args) {
        List<BackendServer> shown = List.copyOf(proxy.getServers());
        if (args.length > 0) {
            Optional<BackendServer> only = proxy.getServer(args[0]);
            if (only.isEmpty()) {
                source.sendMessage(proxy.config().messages().get("unknown-server", "server", args[0]));
                return;
            }
            shown = List.of(only.get());
        }
        StringBuilder out = new StringBuilder("§b§lPlayers §r§8(" + proxy.networkPlayerCount() + " online)");
        var remote = proxy.cluster().remotePlayers();
        for (BackendServer server : shown) {
            List<String> names = java.util.stream.Stream.concat(
                    server.getPlayers().stream().map(Player::getName),
                    remote.stream().filter(player -> server.getName().equalsIgnoreCase(player.server()))
                            .map(player -> player.name() + "§8@" + player.proxy() + "§f"))
                    .sorted().toList();
            out.append("\n §8» §6").append(server.getName()).append(" §8(§f").append(names.size()).append("§8) §f")
                    .append(names.isEmpty() ? "§8-" : String.join("§8, §f", names));
        }
        source.sendMessage(out.toString());
    }

    private static void send(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length < 2) {
            source.sendMessage("§cUsage: /send <player|all|current> <server>");
            return;
        }
        boolean group = proxy.config().isGroup(args[1]);
        Optional<BackendServerImpl> target = proxy.servers().get(args[1]);
        if (target.isEmpty() && !group) {
            source.sendMessage(proxy.config().messages().get("unknown-server", "server", args[1]));
            return;
        }
        List<Player> players;
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "all" -> players = List.copyOf(proxy.getPlayers());
            case "current" -> {
                if (!(source instanceof Player self) || self.getCurrentServer().isEmpty()) {
                    source.sendMessage("§cYou are not on a server.");
                    return;
                }
                players = List.copyOf(self.getCurrentServer().get().getPlayers());
            }
            default -> {
                Optional<Player> player = proxy.getPlayer(args[0]);
                if (player.isEmpty()) {
                    source.sendMessage(target.isPresent() && proxy.cluster().sendRemote(args[0], target.get().getName())
                            ? "§7Sending §6" + args[0] + " §7(on another proxy) to §6" + args[1]
                            : "§cNo player named " + args[0] + " is online.");
                    return;
                }
                players = List.of(player.get());
            }
        }
        for (Player player : players) {
            // A group spreads the players with the routing strategy, one at a time.
            Optional<BackendServerImpl> destination = group ? best(proxy, player, args[1]) : target;
            destination.ifPresent(server -> connect(proxy, player, server, source));
        }
        source.sendMessage("§7Sending " + players.size() + " player(s) to §6" + args[1]);
    }

    private static void find(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length < 1) {
            source.sendMessage("§cUsage: /find <player>");
            return;
        }
        proxy.getPlayer(args[0]).ifPresentOrElse(
                player -> source.sendMessage("§6" + player.getName() + " §7is on §6"
                        + player.getCurrentServer().map(BackendServer::getName).orElse("no server")
                        + " §7(" + player.getDeviceOs() + ", " + player.getPing() + " ms)"),
                () -> proxy.cluster().findRemote(args[0]).ifPresentOrElse(
                        remote -> source.sendMessage("§6" + remote.name() + " §7is on §6"
                                + (remote.server() == null ? "no server" : remote.server()) + " §7through proxy §6" + remote.proxy()),
                        () -> source.sendMessage("§cNo player named " + args[0] + " is online.")));
    }

    private static void kick(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length < 1) {
            source.sendMessage("§cUsage: /gkick <player> [reason]");
            return;
        }
        String reason = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : "Kicked from the network";
        proxy.getPlayer(args[0]).ifPresentOrElse(player -> {
            player.disconnect(reason);
            source.sendMessage("§7Kicked §6" + player.getName());
        }, () -> source.sendMessage(proxy.cluster().kickRemote(args[0], reason)
                ? "§7Kicked §6" + args[0] + " §7on another proxy"
                : "§cNo player named " + args[0] + " is online."));
    }

    private static void alert(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length == 0) {
            source.sendMessage("§cUsage: /alert <message>");
            return;
        }
        String message = proxy.config().messages().get("prefix") + String.join(" ", args);
        proxy.broadcast(message);
        proxy.cluster().alert(message);
    }

    private static void servers(BeaconProxy proxy, CommandSource source) {
        BeaconConfig config = proxy.config();
        List<BackendServerImpl> all = List.copyOf(proxy.servers().all());
        long online = all.stream().filter(server -> server.getStatus().state() == ServerStatus.State.ONLINE).count();
        int width = all.stream().mapToInt(server -> server.getName().length()).max().orElse(6);
        StringBuilder out = new StringBuilder("§b§lServers §r§8(" + online + "/" + all.size() + " online, strategy "
                + config.routing().strategy().name().toLowerCase(Locale.ROOT).replace('_', '-') + ")");
        for (BackendServerImpl server : all) {
            ServerStatus status = server.getStatus();
            String dot = switch (status.state()) {
                case ONLINE -> "§a■";
                case OFFLINE -> "§c■";
                case UNKNOWN -> "§7■";
            };
            String state = switch (status.state()) {
                case ONLINE -> "§a" + String.format("%4d ms", status.latencyMillis());
                case OFFLINE -> "§coffline";
                case UNKNOWN -> "§7unknown";
            };
            String address = server.getInfo().address().getHostString() + ":" + server.getInfo().address().getPort();
            out.append("\n ").append(dot).append(" §f").append(String.format("%-" + width + "s", server.getName()))
                    .append("  §7").append(String.format("%-21s", address)).append("  ").append(String.format("%-9s", state))
                    .append("  §f").append(server.getPlayers().size()).append(" §7player(s)");
            if (status.maxPlayers() > 0) {
                out.append(" §8(").append(status.onlinePlayers()).append("/").append(status.maxPlayers()).append(" reported)");
            }
            server.getHealth().ifPresent(health -> out.append(" §7TPS ")
                    .append(health.tps() >= 18 ? "§a" : health.tps() >= config.healthCheck().minTps() ? "§e" : "§c")
                    .append(String.format(Locale.ROOT, "%.1f", health.tps()))
                    .append(" §7mem §f").append(Math.round(health.memoryPercent())).append("%"));
            if (server.software() != null) {
                out.append(" §8").append(server.software());
            }
            if (proxy.maintenance().isServer(server.getName())) {
                out.append(" §e[maintenance]");
            }
            Integer waiting = proxy.queue().sizes().get(server.getName());
            if (waiting != null) {
                out.append(" §6[queue ").append(waiting).append("]");
            }
            if (server.getInfo().restricted()) {
                out.append(" §d[restricted]");
            }
            List<String> groups = config.groups().entrySet().stream()
                    .filter(entry -> entry.getValue().stream().anyMatch(member -> member.equalsIgnoreCase(server.getName())))
                    .map(java.util.Map.Entry::getKey).toList();
            if (!groups.isEmpty()) {
                out.append(" §8{").append(String.join(", ", groups)).append("}");
            }
        }
        source.sendMessage(out.toString());
    }

    private static void scale(BeaconProxy proxy, CommandSource source, String[] args) {
        BeaconConfig.Scaling settings = proxy.config().scaling();
        if (args.length >= 2) {
            BeaconConfig.ScalingGroup rules = settings.groups().get(args[0]);
            if (rules == null) {
                source.sendMessage("§cNo scaled group named " + args[0] + ".");
            } else if (!args[1].equalsIgnoreCase("up") && !args[1].equalsIgnoreCase("down")) {
                // Anything but "up" used to stop a server: a typo took one down.
                source.sendMessage("§cUsage: /scale <group> <up|down>");
            } else if (args[1].equalsIgnoreCase("up")) {
                source.sendMessage(proxy.scaling().start(args[0], rules, "asked by " + source.getName())
                        .map(name -> "§aStarting §f" + name).orElse("§cCould not start a server; see the console."));
            } else {
                source.sendMessage(proxy.scaling().stopOne(args[0])
                        .map(name -> "§7Stopping §f" + name).orElse("§7No started server in " + args[0] + "."));
            }
            return;
        }
        StringBuilder out = new StringBuilder("§b§lAuto scaling §r" + (settings.enabled() ? "§aon" : "§8off"));
        settings.groups().forEach((group, rules) -> {
            var mine = proxy.scaling().managed().stream().filter(server -> server.group().equals(group)).toList();
            out.append("\n §8» §6").append(group).append(" §f").append(mine.size()).append(" §7started §8(min ")
                    .append(rules.min()).append(", max ").append(rules.max()).append(")");
            mine.forEach(server -> out.append("\n    §7").append(server.name()).append(" §8:").append(server.port())
                    .append(server.ready() ? " §aup" : " §estarting"));
        });
        source.sendMessage(out.toString());
    }

    private static void proxies(BeaconProxy proxy, CommandSource source) {
        if (!proxy.cluster().isEnabled()) {
            source.sendMessage("§7This proxy is not in a cluster (cluster.enabled in config.yml).");
            return;
        }
        StringBuilder out = new StringBuilder("§b§lCluster §r§8(" + proxy.networkPlayerCount() + " player(s) in total)");
        out.append("\n §a■ §f").append(proxy.config().cluster().name()).append(" §8(this proxy) §f")
                .append(proxy.getPlayerCount()).append(" §7player(s)");
        for (var node : proxy.cluster().liveNodes()) {
            out.append("\n §a■ §f").append(node.name()).append(" §f").append(node.players().size()).append(" §7player(s)");
        }
        proxy.cluster().peerLinks().forEach((address, up) -> {
            if (!up) {
                out.append("\n §c■ §7").append(address).append(" §cunreachable");
            }
        });
        source.sendMessage(out.toString());
    }

    private static void queue(BeaconProxy proxy, CommandSource source, String[] args) {
        if (!(source instanceof Player player)) {
            Map<String, Integer> sizes = proxy.queue().sizes();
            source.sendMessage(sizes.isEmpty() ? "§7Nobody is waiting. §8(priorities: " + proxy.queue().describeLevels() + ")"
                    : "§b§lQueues §r§8(priorities: " + proxy.queue().describeLevels() + ")\n" + sizes.entrySet().stream()
                    .map(entry -> " §8» §6" + entry.getKey() + " §f" + entry.getValue() + " §7waiting")
                    .collect(Collectors.joining("\n")));
            return;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("leave")) {
            player.sendMessage(proxy.queue().leave(player) ? "§7You left the queue." : "§7You are not in a queue.");
            return;
        }
        Optional<String> server = proxy.queue().queuedFor(player);
        player.sendMessage(server.isEmpty() ? "§7You are not in a queue."
                : "§7You are §6#" + proxy.queue().position(player).orElse(1) + " §7in the queue for §6" + server.get()
                + " §8(priority " + proxy.queue().priority(player) + ")");
    }

    private static void sendCommand(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length < 2) {
            source.sendMessage("§cUsage: /sendcmd <server|all> <command>");
            return;
        }
        String command = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        if (args[0].equalsIgnoreCase("all")) {
            int sent = 0;
            for (BackendServerImpl server : proxy.servers().all()) {
                if (proxy.getMessenger().dispatchCommand(server, command)) {
                    sent++;
                }
            }
            source.sendMessage("§7Sent §f/" + command + " §7to " + sent + " linked server(s).");
            return;
        }
        Optional<BackendServerImpl> server = proxy.servers().get(args[0]);
        if (server.isEmpty()) {
            source.sendMessage(proxy.config().messages().get("unknown-server", "server", args[0]));
        } else if (proxy.getMessenger().dispatchCommand(server.get(), command)) {
            source.sendMessage("§7Sent §f/" + command + " §7to §6" + server.get().getName());
        } else {
            source.sendMessage("§c" + server.get().getName() + " is not linked: install Beacon-PNX with the link enabled.");
        }
    }

    private static void reload(BeaconProxy proxy, CommandSource source) {
        try {
            proxy.reload();
            source.sendMessage("§aconfig.yml reloaded. Listener and network settings apply after a restart.");
        } catch (ConfigException e) {
            source.sendMessage("§cconfig.yml was not reloaded:\n" + e.getMessage());
        }
    }

    private static void restart(BeaconProxy proxy, CommandSource source, String[] args) {
        String reason = args.length == 0 ? "Restarted by " + source.getName() : String.join(" ", args);
        try {
            proxy.restart(reason);
        } catch (ConfigException e) {
            source.sendMessage("§cBeacon was not restarted, config.yml has errors:\n" + e.getMessage());
        }
    }

    private static void help(BeaconProxy proxy, CommandSource source) {
        StringBuilder out = new StringBuilder("§b§lProxy commands");
        proxy.getCommandManager().getCommands().forEach((name, command) -> {
            if (command.permission() == null || source.hasPermission(command.permission())) {
                out.append("\n §8» §b").append(command.usage().isEmpty() ? "/" + name : command.usage())
                        .append(" §8- §r").append(command.description());
            }
        });
        source.sendMessage(out.toString());
    }

    /** The server or group name closest to a mistyped {@code name}, when one is close enough. */
    static Optional<String> suggestion(BeaconProxy proxy, String name) {
        String typed = name.toLowerCase(Locale.ROOT);
        List<String> names = new java.util.ArrayList<>();
        proxy.servers().all().forEach(server -> names.add(server.getName()));
        names.addAll(proxy.config().groups().keySet());
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (String candidate : names) {
            String lower = candidate.toLowerCase(Locale.ROOT);
            int distance = lower.startsWith(typed) ? 0 : distance(typed, lower);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best != null && bestDistance <= Math.max(2, typed.length() / 3) ? Optional.of(best) : Optional.empty();
    }

    /** Levenshtein distance. */
    static int distance(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    private static String serverPermission(BackendServer server) {
        return "beacon.server." + server.getName().toLowerCase(Locale.ROOT);
    }
}
