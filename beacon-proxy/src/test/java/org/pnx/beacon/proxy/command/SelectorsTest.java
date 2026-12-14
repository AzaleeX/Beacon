package org.pnx.beacon.proxy.command;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.command.Command;
import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.api.player.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SelectorsTest {

    private static final Player ALICE = player("Alice");
    private static final Player BOB = player("Bob");
    private static final List<Player> ONLINE = List.of(ALICE, BOB);

    @Test
    void selfAndNearestAreTheSender() {
        for (String selector : List.of("@s", "@p", "@n", "@S")) {
            List<String[]> runs = Selectors.expand("/find <player>", new String[]{selector}, ALICE, ONLINE, new Random(1));
            assertEquals(1, runs.size());
            assertEquals("Alice", runs.getFirst()[0], selector);
        }
    }

    @Test
    void randomIsAnOnlinePlayer() {
        String picked = Selectors.expand("/pinfo <player>", new String[]{"@r"}, ALICE, ONLINE, new Random(5)).getFirst()[0];
        assertTrue(picked.equals("Alice") || picked.equals("Bob"), picked);
    }

    @Test
    void allIsAllWhereTheParameterTakesItAndOneRunPerPlayerElsewhere() {
        List<String[]> send = Selectors.expand("/send <player|all|current> <server>", new String[]{"@a", "games"},
                ALICE, ONLINE, new Random(1));
        assertEquals(List.of("all", "games"), Arrays.asList(send.getFirst()));
        assertEquals(1, send.size());

        List<String[]> find = Selectors.expand("/find <player>", new String[]{"@e"}, ALICE, ONLINE, new Random(1));
        assertEquals(List.of("Alice", "Bob"), find.stream().map(run -> run[0]).toList());
    }

    @Test
    void textAndNonPlayerArgumentsAreLeftAsTyped() {
        List<String[]> runs = Selectors.expand("/msg <player> <message>", new String[]{"@s", "@a", "hi"}, ALICE, ONLINE,
                new Random(1));
        assertEquals(1, runs.size(), "@a inside the message is text");
        assertEquals(List.of("Alice", "@a", "hi"), Arrays.asList(runs.getFirst()));
        List<String[]> server = Selectors.expand("/server [server]", new String[]{"@s"}, ALICE, ONLINE, new Random(1));
        assertEquals("@s", server.getFirst()[0]);
    }

    @Test
    void theCommandManagerRunsTheExpandedArguments() {
        CommandManagerImpl commands = new CommandManagerImpl(() -> "no");
        List<String> seen = new ArrayList<>();
        commands.register(null, "find", new Command() {
            @Override
            public void execute(CommandSource source, String[] args) {
                seen.add(String.join(" ", args));
            }

            @Override
            public String usage() {
                return "/find <player>";
            }
        });
        commands.onlinePlayers(() -> ONLINE);
        commands.execute(ALICE, "/find @s");
        commands.execute(ALICE, "find @a");
        assertEquals(List.of("Alice", "Alice", "Bob"), seen);
    }

    private static Player player(String name) {
        return (Player) java.lang.reflect.Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "hasPermission" -> true;
                    case "toString" -> name;
                    case "hashCode" -> name.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> method.getReturnType() == boolean.class ? false : null;
                });
    }
}
