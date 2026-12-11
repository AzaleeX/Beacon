package org.pnx.beacon.proxy.command;

import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.maintenance.MaintenanceManager;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.pnx.beacon.proxy.util.Durations;

import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

import static org.pnx.beacon.proxy.command.BuiltinCommands.command;

/**
 * {@code /maintenance}: network or per-server maintenance, optionally after a countdown.
 * <pre>
 * /maintenance                     status
 * /maintenance on [delay]          whole network, e.g. /maintenance on 5m
 * /maintenance off
 * /maintenance &lt;server&gt; on|off [delay]
 * /maintenance cancel [server]     stops a countdown
 * </pre>
 */
final class MaintenanceCommand {

    private static final String USAGE = "§cUsage: /maintenance [on|off] [delay], /maintenance <server> on|off [delay], "
            + "/maintenance cancel [server]";

    private MaintenanceCommand() {
    }

    static void register(BeaconProxy proxy, CommandManagerImpl commands) {
        commands.register(null, "maintenance", command("beacon.command.maintenance",
                "Puts the network or a server in maintenance", "/maintenance [action]",
                (source, args) -> run(proxy, source, args)));
    }

    private static void run(BeaconProxy proxy, CommandSource source, String[] args) {
        MaintenanceManager maintenance = proxy.maintenance();
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            status(proxy, source);
            return;
        }
        String first = args[0].toLowerCase(Locale.ROOT);
        switch (first) {
            case "on", "off" -> {
                if (args.length > 1 && Durations.parse(args[1]).isEmpty() && proxy.servers().get(args[1]).isPresent()) {
                    // "/maintenance on games" reads as "/maintenance games on"
                    String[] reordered = args.clone();
                    reordered[0] = args[1];
                    reordered[1] = args[0];
                    run(proxy, source, reordered);
                    return;
                }
                if (!validDelay(args, 1, source)) {
                    return;
                }
                Optional<Duration> delay = delay(args, 1);
                maintenance.setNetwork(first.equals("on"), delay.orElse(Duration.ZERO));
                source.sendMessage(first.equals("off") ? "§aNetwork maintenance is off."
                        : delay.isPresent() ? "§eNetwork maintenance starts in " + Durations.format(delay.get()) + "."
                        : "§eThe network is now in maintenance.");
            }
            case "cancel" -> {
                String target = args.length > 1 ? args[1] : "network";
                source.sendMessage(maintenance.cancel(target)
                        ? "§aCancelled the maintenance countdown of " + target + "."
                        : "§7No countdown running for " + target + ".");
            }
            default -> {
                Optional<BackendServerImpl> server = proxy.servers().get(args[0]);
                if (server.isEmpty() || args.length < 2
                        || !(args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off"))) {
                    source.sendMessage(server.isEmpty() && args.length >= 2
                            ? proxy.config().messages().get("unknown-server", "server", args[0]) : USAGE);
                    return;
                }
                if (!validDelay(args, 2, source)) {
                    return;
                }
                Optional<Duration> delay = delay(args, 2);
                boolean on = args[1].equalsIgnoreCase("on");
                maintenance.setServer(server.get(), on, delay.orElse(Duration.ZERO));
                source.sendMessage(!on ? "§a" + server.get().getName() + " is out of maintenance."
                        : delay.isPresent() ? "§e" + server.get().getName() + " goes into maintenance in "
                        + Durations.format(delay.get()) + "."
                        : "§e" + server.get().getName() + " is now in maintenance; its players were moved.");
            }
        }
    }

    /** The delay at {@code index}, if one was given. */
    private static Optional<Duration> delay(String[] args, int index) {
        return args.length > index ? Durations.parse(args[index]) : Optional.empty();
    }

    /** False, after telling the source, when the argument at {@code index} is not a duration. */
    private static boolean validDelay(String[] args, int index, CommandSource source) {
        if (args.length > index && Durations.parse(args[index]).isEmpty()) {
            source.sendMessage("§c" + args[index] + " is not a delay. Use 30s, 5m, 1h...");
            return false;
        }
        return true;
    }

    private static void status(BeaconProxy proxy, CommandSource source) {
        MaintenanceManager maintenance = proxy.maintenance();
        source.sendMessage(String.join("\n",
                "§b§lMaintenance",
                " §8» §bNetwork " + (maintenance.isNetwork() ? "§cin maintenance" : "§aopen"),
                " §8» §bServers " + (maintenance.servers().isEmpty() ? "§aall open" : "§e" + String.join("§8, §e", maintenance.servers())),
                " §8» §bCountdowns " + (maintenance.pending().isEmpty() ? "§8none" : "§f" + String.join(", ", maintenance.pending())),
                " §8» §bPlayers with §f" + MaintenanceManager.BYPASS + " §7are never affected."));
    }
}
