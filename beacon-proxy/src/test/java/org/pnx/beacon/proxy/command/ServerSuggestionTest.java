package org.pnx.beacon.proxy.command;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerSuggestionTest {

    @Test
    void levenshteinDistance() {
        assertEquals(0, BuiltinCommands.distance("lobby", "lobby"));
        assertEquals(1, BuiltinCommands.distance("loby", "lobby"));
        assertEquals(2, BuiltinCommands.distance("gmaes", "games"));
        assertEquals(5, BuiltinCommands.distance("", "games"));
    }

    @Test
    void joinAddressDropsTheNetherNetUrl() {
        assertEquals("127.0.0.1:19132", NetworkCommands.joinAddress("http://127.0.0.1:19132:19132"));
        assertEquals("play.example.com:19132", NetworkCommands.joinAddress("play.example.com:19132"));
        assertEquals("mc.example.com", NetworkCommands.joinAddress("https://mc.example.com/signal"));
        assertEquals("-", NetworkCommands.joinAddress(""));
    }
}
