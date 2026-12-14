package org.pnx.beacon.proxy.command;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketRecipient;
import org.cloudburstmc.protocol.bedrock.data.command.CommandData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandOverloadData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandParam;
import org.cloudburstmc.protocol.bedrock.data.command.CommandParamData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandPermissionLevel;
import org.cloudburstmc.protocol.bedrock.packet.AvailableCommandsPacket;
import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.command.Command;
import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.proxy.network.ProtocolCodecs;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandTreeTest {

    @Test
    void proxyCommandsReachThePlayerAndSurviveTheWire() throws Exception {
        CommandManagerImpl commands = new CommandManagerImpl(() -> "no");
        commands.register(null, "server", command("beacon.command.server", "/server [server]"));
        commands.register(null, "hub", command("beacon.command.hub", "/hub"), "lobby");
        commands.register(null, "send", command("beacon.command.send", "/send <player|all> <server>"));
        commands.register(null, "end", command("beacon.command.end", "/end"));

        AvailableCommandsPacket packet = new AvailableCommandsPacket();
        packet.getCommands().add(serverCommand("list"));
        packet.getCommands().add(serverCommand("hub"));

        List<String> allowed = List.of("beacon.command.server", "beacon.command.hub", "beacon.command.send");
        CommandTree.inject(packet, commands.entries(), command -> allowed.contains(command.permission()),
                List.of("lobby", "survival"));

        // Through the real codec, as the player receives it.
        BedrockCodec codec = new ProtocolCodecs(true).forProtocol(2193).orElseThrow().full();
        ByteBuf buffer = Unpooled.buffer();
        codec.tryEncode(codec.createHelper(), buffer, packet);
        int id = codec.getPacketDefinition(AvailableCommandsPacket.class).getId();
        AvailableCommandsPacket received = (AvailableCommandsPacket) codec.tryDecode(codec.createHelper(), buffer, id,
                PacketRecipient.CLIENT);
        buffer.release();

        Map<String, CommandData> byName = received.getCommands().stream()
                .collect(Collectors.toMap(CommandData::getName, Function.identity()));
        assertTrue(byName.containsKey("list"), "server commands stay");
        assertFalse(byName.containsKey("end"), "commands the player cannot use are not shown");
        assertEquals("Beacon command", byName.get("server").getDescription());
        assertEquals("PNX command", byName.get("hub").getDescription(), "the server's /hub is left as it is");
        assertEquals(1, received.getCommands().stream().filter(data -> data.getName().equals("hub")).count());

        CommandParamData target = byName.get("server").getOverloads()[0].getOverloads()[0];
        assertTrue(target.isOptional());
        assertEquals(List.of("lobby", "survival"), List.copyOf(target.getEnumData().getValues().keySet()));

        CommandParamData[] send = byName.get("send").getOverloads()[0].getOverloads();
        assertEquals(CommandParam.SELECTION.getParamType(), send[0].getType().getParamType());
        assertFalse(send[0].isOptional());
        assertTrue(send[1].getEnumData().isSoft());
    }

    @Test
    void freeTextTakesTheRestOfTheLine() {
        List<CommandParamData> parameters = CommandTree.parameters("/gkick <player> [reason] [ignored]", null);
        assertEquals(2, parameters.size());
        assertEquals("reason", parameters.get(1).getName());
        assertEquals(CommandParam.RAW_TEXT.getParamType(), parameters.get(1).getType().getParamType());
        assertNull(parameters.get(1).getEnumData());
        assertTrue(CommandTree.parameters("/glist", null).isEmpty());
        assertTrue(CommandTree.parameters(null, null).isEmpty());
    }

    private static CommandData serverCommand(String name) {
        return new CommandData(name, "PNX command", EnumSet.noneOf(CommandData.Flag.class), CommandPermissionLevel.ANY,
                null, List.of(), new CommandOverloadData[]{new CommandOverloadData(false, new CommandParamData[0])});
    }

    private static Command command(String permission, String usage) {
        return new Command() {
            @Override
            public void execute(CommandSource source, String[] args) {
            }

            @Override
            public String permission() {
                return permission;
            }

            @Override
            public String description() {
                return "Beacon command";
            }

            @Override
            public String usage() {
                return usage;
            }
        };
    }

    @Test
    void theServersCommandsAreNeverChangedAndNoLabelIsClaimedTwice() {
        java.util.Map<String, java.util.Set<org.cloudburstmc.protocol.bedrock.data.command.CommandEnumConstraint>> aliases =
                new java.util.LinkedHashMap<>();
        for (String alias : List.of("w", "tell", "msg")) {
            aliases.put(alias, EnumSet.noneOf(org.cloudburstmc.protocol.bedrock.data.command.CommandEnumConstraint.class));
        }
        CommandData tell = new CommandData("tell", "Sends a private message", EnumSet.noneOf(CommandData.Flag.class),
                CommandPermissionLevel.ANY, new org.cloudburstmc.protocol.bedrock.data.command.CommandEnumData("tellAliases", aliases, false),
                List.of(), new CommandOverloadData[0]);
        CommandData banlist = serverCommand("banlist");
        AvailableCommandsPacket packet = new AvailableCommandsPacket();
        packet.getCommands().add(tell);
        packet.getCommands().add(banlist);
        CommandManagerImpl commands = new CommandManagerImpl(() -> "no");
        commands.register(null, "msg", command(null, "/msg <player> <message>"));
        commands.register(null, "help", command(null, "/help"));
        commands.register(null, "banlist", command(null, "/banlist"));
        commands.register(null, "uptime", command(null, "/uptime"));
        CommandTree.inject(packet, commands.entries(), command -> true, List.of("lobby"));

        // PowerNukkitX's /tell (which /msg is an alias of) and /banlist stay exactly as sent, and /help, which
        // the client runs itself, is never declared: either made the client drop the whole command list.
        assertTrue(packet.getCommands().get(0) == tell && packet.getCommands().get(1) == banlist);
        assertEquals(List.of("tell", "banlist", "uptime"), packet.getCommands().stream().map(CommandData::getName).toList());
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (CommandData data : packet.getCommands()) {
            java.util.Set<String> labels = new java.util.HashSet<>();
            labels.add(data.getName());
            if (data.getAliases() != null) {
                labels.addAll(data.getAliases().getValues().keySet());
            }
            for (String label : labels) {
                assertTrue(seen.add(label), "/" + label + " is claimed twice");
            }
        }
    }
}
