package org.pnx.beacon.proxy.command;

import org.pnx.beacon.api.command.Command;
import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.proxy.BeaconProxy;
import org.pnx.beacon.proxy.account.AccountManager;
import org.pnx.beacon.proxy.session.ProxiedPlayer;
import org.pnx.beacon.proxy.util.Durations;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;

import static org.pnx.beacon.proxy.command.BuiltinCommands.command;

/** Accounts, two-factor authentication and the network whitelist: /2fa, /seen, /gwhitelist. */
final class AccountCommands {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private AccountCommands() {
    }

    static void register(BeaconProxy proxy, CommandManagerImpl commands) {
        // No permission: a locked player must always be able to type their code.
        commands.register(null, "2fa", new Command() {
            @Override
            public void execute(CommandSource source, String[] args) {
                twoFactor(proxy, source, args);
            }

            @Override
            public String description() {
                return "Two-factor authentication of your account";
            }

            @Override
            public String usage() {
                return "/2fa [code|setup|confirm|disable|reset]";
            }
        });
        commands.register(null, "seen", command("beacon.command.seen", "Shows a player's account",
                "/seen <player>", (source, args) -> seen(proxy, source, args)));
        commands.register(null, "gwhitelist", command("beacon.command.whitelist", "Network whitelist",
                "/gwhitelist [on|off|add|remove|list] [player]", (source, args) -> whitelist(proxy, source, args)));
    }

    private static void twoFactor(BeaconProxy proxy, CommandSource source, String[] args) {
        AccountManager accounts = proxy.accounts();
        if (args.length >= 2 && args[0].equalsIgnoreCase("reset")) {
            if (!source.hasPermission("beacon.command.2fa.reset")) {
                source.sendMessage(proxy.config().messages().get("no-permission"));
                return;
            }
            source.sendMessage(accounts.reset(args[1]) ? "§aTwo-factor authentication of §f" + args[1] + " §awas removed."
                    : "§7" + args[1] + " has no two-factor authentication.");
            return;
        }
        if (!(source instanceof ProxiedPlayer player)) {
            source.sendMessage("§cUsage from the console: /2fa reset <player>");
            return;
        }
        String action = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "" -> player.sendMessage(accounts.hasTwoFactor(player)
                    ? "§aTwo-factor authentication is on." + (player.isLocked() ? " §eType §f/2fa <code>§e." : "")
                    : "§7Two-factor authentication is off. §f/2fa setup §7turns it on.");
            case "setup" -> {
                String[] setup = accounts.beginSetup(player);
                player.sendMessage(String.join("\n",
                        "§b§lTwo-factor authentication",
                        "§71. In an authenticator app (Google Authenticator, Authy...), add an account with this key:",
                        "§f" + setup[0].replaceAll("(.{4})", "$1 ").trim(),
                        "§72. Then type §f/2fa confirm <code> §7with the 6-digit code it shows."));
            }
            case "confirm" -> player.sendMessage(args.length > 1 && accounts.confirmSetup(player, args[1])
                    ? "§aTwo-factor authentication is on. You will be asked for a code on new connections."
                    : "§cWrong code. Check your phone's clock and try again.");
            case "disable" -> player.sendMessage(args.length > 1 && accounts.disable(player, args[1])
                    ? "§7Two-factor authentication is off."
                    : "§cCannot turn it off: wrong code, or your rank requires it.");
            default -> {
                // A correct code is answered by the "verified" message.
                if (!accounts.verify(player, args[0])) {
                    player.sendMessage("§cWrong code.");
                }
            }
        }
    }

    private static void seen(BeaconProxy proxy, CommandSource source, String[] args) {
        if (args.length == 0) {
            source.sendMessage("§cUsage: /seen <player>");
            return;
        }
        Optional<AccountManager.Account> found = proxy.accounts().find(args[0]);
        if (found.isEmpty()) {
            source.sendMessage("§7No account for " + args[0] + ".");
            return;
        }
        AccountManager.Account account = found.get();
        boolean online = proxy.getPlayer(account.name).isPresent();
        source.sendMessage(String.join("\n",
                "§b§l" + account.name + (online ? " §r§aonline" : " §r§7offline"),
                " §8» §7XUID §f" + (account.xuid == null ? "-" : account.xuid),
                " §8» §7First seen §f" + DATE.format(Instant.ofEpochMilli(account.firstSeen))
                        + "   §7Last seen §f" + DATE.format(Instant.ofEpochMilli(account.lastSeen)),
                " §8» §7Play time §f" + Durations.format(Duration.ofSeconds(account.playtimeSeconds))
                        + "   §7Last server §f" + (account.lastServer == null ? "-" : account.lastServer),
                " §8» §7Last address §f" + (source.hasPermission("beacon.command.seen.address") ? account.lastAddress : "§8hidden"),
                " §8» §7Previous names §f" + (account.previousNames.isEmpty() ? "-" : String.join(", ", account.previousNames)),
                " §8» §7Two-factor §f" + (account.hasTwoFactor() ? "on" : "off")));
    }

    private static void whitelist(BeaconProxy proxy, CommandSource source, String[] args) {
        AccountManager accounts = proxy.accounts();
        String action = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "on", "off" -> {
                accounts.setWhitelistEnabled(action.equals("on"));
                source.sendMessage(action.equals("on")
                        ? "§eThe network whitelist is on: only listed players (and beacon.whitelist.bypass) can join."
                        : "§aThe network whitelist is off.");
            }
            case "add", "remove" -> {
                if (args.length < 2) {
                    source.sendMessage("§cUsage: /gwhitelist " + action + " <player|xuid>");
                    return;
                }
                boolean changed = action.equals("add") ? accounts.whitelistAdd(args[1]) : accounts.whitelistRemove(args[1]);
                source.sendMessage(changed ? "§a" + (action.equals("add") ? "Added " : "Removed ") + "§f" + args[1]
                        : "§7Nothing changed for " + args[1] + ".");
            }
            case "list" -> source.sendMessage("§b§lWhitelist §r" + (accounts.isWhitelistEnabled() ? "§aon" : "§8off")
                    + "§8 (" + accounts.whitelist().size() + ")\n§f" + String.join("§8, §f", accounts.whitelist()));
            default -> source.sendMessage("§cUsage: /gwhitelist [on|off|add|remove|list] [player]");
        }
    }
}
