package org.pnx.beacon.proxy.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigMigratorTest {

    private static final String OLD_CONFIG = """
            # My network
            listener:
              port: 19200
              motd: "§aMy server"
            servers:
              lobby:
                address: "127.0.0.1:19133"
            try: [lobby]
            forwarding:
              secret: "my-own-secret-0123456789"
            """;

    @Test
    void newSectionsAreAppendedAndNothingElseChanges(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.yml");
        Files.writeString(file, OLD_CONFIG, StandardCharsets.UTF_8);

        BeaconConfig config = ConfigLoader.load(file);
        String migrated = Files.readString(file, StandardCharsets.UTF_8);

        assertTrue(migrated.startsWith(OLD_CONFIG), "what the user wrote is kept as it was");
        assertEquals(OLD_CONFIG, Files.readString(dir.resolve("config.yml.bak"), StandardCharsets.UTF_8));
        for (String section : List.of("groups:", "routing:", "firewall:", "maintenance:", "api:", "console:")) {
            assertTrue(migrated.contains("\n" + section), section + " was added");
        }
        assertTrue(migrated.contains("# How a server is picked inside a group"), "comments come along");
        assertFalse(migrated.contains("{{API_TOKEN}}"), "the API token is generated");
        assertFalse(migrated.contains("{{SECRET}}"));
        assertEquals(1, migrated.split("\nlistener:", -1).length - 1 + (migrated.startsWith("listener:") ? 1 : 0),
                "existing sections are not duplicated");

        assertEquals(19200, config.listener().port());
        assertEquals("my-own-secret-0123456789", config.forwarding().secret());
        assertEquals(BeaconConfig.RoutingStrategy.LEAST_PLAYERS, config.routing().strategy());
        assertTrue(config.console().banner());

        // Second start: nothing left to add, the file stays as it is.
        ConfigLoader.load(file);
        assertEquals(migrated, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void brokenFilesAreNeverTouched(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.yml");
        Files.writeString(file, "listener: [unclosed", StandardCharsets.UTF_8);
        assertTrue(ConfigMigrator.addMissingSections(file, ConfigLoader.defaultTemplate()).isEmpty());
        assertEquals("listener: [unclosed", Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void blocksKeepTheirComments() {
        Map<String, String> blocks = ConfigMigrator.topLevelBlocks("""
                # header
                a: 1

                # about b
                # more
                b:
                  c: 2
                  # inner comment
                  d: 3
                """);
        assertEquals("# header\na: 1", blocks.get("a"));
        assertEquals("# about b\n# more\nb:\n  c: 2\n  # inner comment\n  d: 3", blocks.get("b"));
    }
}
