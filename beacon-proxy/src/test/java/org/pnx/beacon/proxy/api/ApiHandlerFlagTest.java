package org.pnx.beacon.proxy.api;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ApiHandlerFlagTest {

    @Test
    void onlyTrueOrFalseSwitchSomething() {
        assertEquals(Optional.of(true), ApiHandler.flag(JsonParser.parseString("{\"enabled\":true}").getAsJsonObject(), "enabled"));
        assertEquals(Optional.of(false), ApiHandler.flag(JsonParser.parseString("{\"enabled\":\"FALSE\"}").getAsJsonObject(), "enabled"));
        assertEquals(Optional.of(true), ApiHandler.flag(JsonParser.parseString("{\"enabled\":\" true \"}").getAsJsonObject(), "enabled"));
        // "yes" used to read as false, and lifted the maintenance it was meant to start.
        assertEquals(Optional.empty(), ApiHandler.flag(JsonParser.parseString("{\"enabled\":\"yes\"}").getAsJsonObject(), "enabled"));
        assertEquals(Optional.empty(), ApiHandler.flag(JsonParser.parseString("{\"enabled\":1}").getAsJsonObject(), "enabled"));
        assertEquals(Optional.empty(), ApiHandler.flag(JsonParser.parseString("{\"enabled\":[true]}").getAsJsonObject(), "enabled"));
        assertEquals(Optional.empty(), ApiHandler.flag(JsonParser.parseString("{}").getAsJsonObject(), "enabled"));
    }
}
