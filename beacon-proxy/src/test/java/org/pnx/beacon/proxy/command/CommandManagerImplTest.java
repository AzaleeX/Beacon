package org.pnx.beacon.proxy.command;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.command.Command;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandManagerImplTest {

    private static final Command NOTHING = (source, args) -> {
    };

    @Test
    void readersSeeEveryChange() {
        CommandManagerImpl commands = new CommandManagerImpl(() -> "no");
        commands.register(null, "Hub", NOTHING, "lobby", "l");
        assertTrue(commands.getCommand("HUB").isPresent());
        assertTrue(commands.getCommand("l").isPresent());
        assertEquals(List.of("lobby", "l"), commands.entries().getFirst().aliases());
        assertThrows(IllegalArgumentException.class, () -> commands.register(null, "lobby", NOTHING));

        commands.register(null, "alert", NOTHING);
        assertEquals(List.of("alert", "hub"), commands.entries().stream().map(CommandManagerImpl.Entry::name).toList());
        assertEquals(2, commands.getCommands().size());

        commands.unregister("lobby");
        assertFalse(commands.getCommand("hub").isPresent());
        assertFalse(commands.getCommand("l").isPresent());
        assertEquals(1, commands.entries().size());
    }

    @Test
    void lookupsFromManyThreadsWhileRegistering() throws Exception {
        CommandManagerImpl commands = new CommandManagerImpl(() -> "no");
        commands.register(null, "stay", NOTHING);
        java.util.concurrent.atomic.AtomicBoolean missed = new java.util.concurrent.atomic.AtomicBoolean();
        Thread[] readers = new Thread[4];
        for (int t = 0; t < readers.length; t++) {
            readers[t] = Thread.ofPlatform().start(() -> {
                for (int i = 0; i < 200_000; i++) {
                    if (commands.getCommand("stay").isEmpty()) {
                        missed.set(true);
                    }
                }
            });
        }
        for (int i = 0; i < 500; i++) {
            commands.register(null, "temp" + i, NOTHING);
            commands.unregister("temp" + i);
        }
        for (Thread reader : readers) {
            reader.join();
        }
        assertFalse(missed.get(), "a command never disappears while others change");
    }
}
