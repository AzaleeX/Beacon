package org.pnx.beacon.proxy.command;

import org.cloudburstmc.protocol.bedrock.data.command.CommandData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandEnumConstraint;
import org.cloudburstmc.protocol.bedrock.data.command.CommandEnumData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandOverloadData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandParam;
import org.cloudburstmc.protocol.bedrock.data.command.CommandParamData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandPermissionLevel;
import org.cloudburstmc.protocol.bedrock.packet.AvailableCommandsPacket;
import org.pnx.beacon.api.command.Command;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Adds the proxy's commands to the command list a server sends to the player.
 * <p>
 * The game only suggests, completes and documents commands that appear in that list, and the list comes
 * from the server, which knows nothing about the proxy. Each proxy command the player may use is added
 * unless the server already answers to one of its labels (the server's commands are never changed), with
 * parameters read
 * from its usage string: {@code <required>} and {@code [optional]}; a parameter naming a server
 * completes with the server names, one naming a player completes with player names, anything else
 * takes the rest of the line.
 */
public final class CommandTree {

    private static final String SERVER_ENUM = "BeaconServer";

    private CommandTree() {
    }

    /**
     * @param commands proxy commands
     * @param canUse   whether the player may use a command
     * @param servers  server names offered for server parameters
     */
    public static void inject(AvailableCommandsPacket packet, Collection<CommandManagerImpl.Entry> commands,
                              Predicate<Command> canUse, Collection<String> servers) {
        Map<String, Set<CommandEnumConstraint>> serverValues = new LinkedHashMap<>();
        servers.forEach(server -> serverValues.put(server, EnumSet.noneOf(CommandEnumConstraint.class)));
        CommandEnumData serverEnum = new CommandEnumData(SERVER_ENUM, serverValues, true);

        // One bad entry makes the client drop the whole list: no command was suggested any more, the
        // server's included. That happened with a /help in it (the client runs /help itself, which is why
        // PowerNukkitX never sends its own) and with a label claimed twice (/msg is also an alias of
        // PowerNukkitX's /tell). So the server's commands are left exactly as sent, and a proxy command whose
        // label the client or the server already uses is not listed: it still runs (the proxy sees commands
        // first), with the server's syntax shown, if any.
        Set<String> taken = serverLabels(packet);
        taken.addAll(CLIENT_LABELS);
        List<CommandData> added = new ArrayList<>();
        for (CommandManagerImpl.Entry entry : commands) {
            if (!canUse.test(entry.command()) || taken.contains(entry.name())
                    || entry.aliases().stream().anyMatch(taken::contains)) {
                continue;
            }
            added.add(toData(entry, serverEnum));
        }
        packet.getCommands().addAll(added);
    }

    /** Labels the client handles itself; a command list declaring one is rejected whole. */
    static final Set<String> CLIENT_LABELS = Set.of("help", "?");

    /** Every name and alias the server's commands answer to, in lower case. */
    static Set<String> serverLabels(AvailableCommandsPacket packet) {
        Set<String> labels = new HashSet<>();
        for (CommandData data : packet.getCommands()) {
            labels.add(data.getName().toLowerCase(Locale.ROOT));
            if (data.getAliases() != null) {
                data.getAliases().getValues().keySet().forEach(alias -> labels.add(alias.toLowerCase(Locale.ROOT)));
            }
        }
        return labels;
    }

    private static CommandData toData(CommandManagerImpl.Entry entry, CommandEnumData serverEnum) {
        CommandEnumData aliases = null;
        if (!entry.aliases().isEmpty()) {
            Map<String, Set<CommandEnumConstraint>> values = new LinkedHashMap<>();
            values.put(entry.name(), EnumSet.noneOf(CommandEnumConstraint.class));
            entry.aliases().forEach(alias -> values.put(alias, EnumSet.noneOf(CommandEnumConstraint.class)));
            aliases = new CommandEnumData(entry.name() + "Aliases", values, false);
        }
        String description = entry.command().description();
        CommandOverloadData overload = new CommandOverloadData(false,
                parameters(entry.command().usage(), serverEnum).toArray(CommandParamData[]::new));
        return new CommandData(entry.name(), description == null ? "" : description,
                EnumSet.noneOf(CommandData.Flag.class), CommandPermissionLevel.ANY, aliases, List.of(),
                new CommandOverloadData[]{overload});
    }

    /** Parameters described by a usage string such as {@code /send <player> <server> [reason]}. */
    static List<CommandParamData> parameters(String usage, CommandEnumData serverEnum) {
        List<CommandParamData> parameters = new ArrayList<>();
        if (usage == null) {
            return parameters;
        }
        String[] tokens = usage.trim().split("\\s+");
        // The first token is the command itself.
        for (int i = 1; i < tokens.length; i++) {
            String token = tokens[i];
            boolean optional = token.startsWith("[");
            if (!optional && !token.startsWith("<")) {
                continue;
            }
            String name = token.substring(1, token.length() - (token.endsWith("]") || token.endsWith(">") ? 1 : 0));
            if (name.isEmpty()) {
                continue;
            }
            CommandParamData parameter = new CommandParamData();
            parameter.setName(name);
            parameter.setOptional(optional);
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("server")) {
                parameter.setEnumData(serverEnum);
            } else if (lower.startsWith("player") || lower.startsWith("target")) {
                parameter.setType(CommandParam.SELECTION);
            } else {
                // Free text takes the rest of the line, so nothing can follow it.
                parameter.setType(CommandParam.RAW_TEXT);
                parameters.add(parameter);
                break;
            }
            parameters.add(parameter);
        }
        return parameters;
    }
}
