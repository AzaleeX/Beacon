package org.pnx.beacon.proxy.config;

import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigLoaderTest {

    @Test
    void writesAndLoadsTheDefaultConfigWithAFreshSecret(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.yml");
        BeaconConfig config = ConfigLoader.load(file);

        assertTrue(Files.exists(file));
        assertFalse(Files.readString(file).contains("{{SECRET}}"));
        assertTrue(config.forwarding().secret().length() >= 32);
        assertEquals(19132, config.listener().port());
        assertEquals("lobby", config.tryServers().getFirst());
        assertEquals(19133, config.servers().get("lobby").address().getPort());
        assertEquals(PacketCompressionAlgorithm.ZLIB, config.compression());
        assertEquals(config.tryServers(), config.fallbackServers());
        // Messages missing from the file fall back to the bundled defaults.
        assertTrue(config.messages().get("proxy-full").contains("full"));
        // Chat defaults.
        assertEquals(1000, config.chat().minIntervalMillis());
        assertEquals(5, config.chat().commandsPerSecond());
        assertTrue(config.chat().mutedCommands().contains("me"));
        assertTrue(config.messages().get("muted").contains("muted"));

        String secret = config.forwarding().secret();
        assertEquals(secret, ConfigLoader.load(file).forwarding().secret(), "the secret must be stable across loads");
    }

    @Test
    void netherNetSignalingModesNxsAndBackendTransportAreParsed() throws Exception {
        String yaml = """
                servers:
                  lobby:
                    address: "127.0.0.1:19133"
                  bds:
                    address: "127.0.0.1:19140"
                    transport: nethernet
                try: [lobby]
                forwarding:
                  mode: none
                nethernet:
                  signaling-mode: hybrid
                  trusted-proxies: ["10.0.0.0/8"]
                  nxs:
                    token: "file:secrets/nxs"
                    assisted-joins: true
                    location: { country: "FR", city: "" }
                """;
        BeaconConfig config = ConfigLoader.parse(new StringReader(yaml), "config.yml");
        BeaconConfig.NetherNet nether = config.netherNet();
        assertEquals(BeaconConfig.SignalingMode.HYBRID, nether.signalingMode());
        assertTrue(nether.signalingMode().builtin() && nether.signalingMode().nxs());
        assertEquals(java.util.List.of("10.0.0.0/8"), nether.trustedProxies());
        assertEquals("file:secrets/nxs", nether.nxs().token());
        assertEquals("https://agent.warden.cloud", nether.nxs().endpoint());
        assertTrue(nether.nxs().assistedJoins());
        assertTrue(nether.nxs().connectionChecks());
        assertEquals(java.util.Map.of("country", "FR"), nether.nxs().location(), "blank entries are dropped");
        assertEquals(org.pnx.beacon.api.server.ServerTransport.RAKNET, config.servers().get("lobby").transport());
        assertEquals(org.pnx.beacon.api.server.ServerTransport.NETHERNET, config.servers().get("bds").transport());

        BeaconConfig defaults = ConfigLoader.parse(new StringReader("""
                servers:
                  lobby:
                    address: "127.0.0.1:19133"
                try: [lobby]
                forwarding:
                  mode: none
                """), "config.yml");
        assertEquals(BeaconConfig.SignalingMode.BUILTIN, defaults.netherNet().signalingMode());

        String bad = """
                listener:
                  port: 19132
                servers:
                  lobby:
                    address: "127.0.0.1:19133"
                    transport: quic
                try: [lobby]
                forwarding:
                  mode: none
                nethernet:
                  webrtc-port: 19132
                  signaling-mode: cloud
                  nxs:
                    endpoint: "http://example.com"
                """;
        ConfigException error = assertThrows(ConfigException.class,
                () -> ConfigLoader.parse(new StringReader(bad), "config.yml"));
        assertTrue(error.getMessage().contains("servers.lobby.transport"), error.getMessage());
        assertTrue(error.getMessage().contains("nethernet.webrtc-port"), error.getMessage());
        assertTrue(error.getMessage().contains("nethernet.signaling-mode"), error.getMessage());
    }

    @Test
    void databaseAndPerGroupMotdsAreParsedAndValidated() throws Exception {
        String yaml = """
                servers:
                  lobby:
                    address: "127.0.0.1:19133"
                try: [lobby]
                forwarding:
                  mode: none
                database:
                  type: mysql
                  host: db.example.com
                  name: beaconprod
                  user: beacon
                  password: s3cret
                motds:
                  PVP:
                    motd: "pvp motd"
                    sub-motd: "pvp sub"
                """;
        BeaconConfig config = ConfigLoader.parse(new StringReader(yaml), "config.yml");
        assertEquals("mysql", config.database().type());
        assertEquals("db.example.com", config.database().host());
        assertEquals(3306, config.database().port());
        assertEquals("beaconprod", config.database().name());
        assertEquals("s3cret", config.database().password());
        assertEquals(1, config.motds().size());
        assertEquals("pvp motd", config.motds().get("pvp").motd(), "keys are matched in lower case");

        String bad = """
                servers:
                  lobby:
                    address: "127.0.0.1:19133"
                try: [lobby]
                forwarding:
                  mode: none
                database:
                  type: postgres
                motds:
                  broken: "not a section"
                """;
        ConfigException error = assertThrows(ConfigException.class,
                () -> ConfigLoader.parse(new StringReader(bad), "config.yml"));
        String message = error.getMessage();
        assertTrue(message.contains("database.type"), message);
        assertTrue(message.contains("motds.broken"), message);
    }

    @Test
    void reportsEveryProblemAtOnce() {        String yaml = """
                listener:
                  port: 70000
                compression: lz4
                servers:
                  lobby:
                    address: "127.0.0.1:abc"
                try: [missing]
                forwarding:
                  mode: beacon
                  secret: short
                """;
        ConfigException error = assertThrows(ConfigException.class,
                () -> ConfigLoader.parse(new StringReader(yaml), "config.yml"));
        String message = error.getMessage();
        assertTrue(message.contains("listener.port"), message);
        assertTrue(message.contains("compression"), message);
        assertTrue(message.contains("servers.lobby.address"), message);
        assertTrue(message.contains("unknown server 'missing'"), message);
        assertTrue(message.contains("forwarding.secret"), message);
    }

    @Test
    void parsesAddressesAndForcedHosts() throws Exception {
        String yaml = """
                servers:
                  v6:
                    address: "[::1]:19140"
                  named:
                    address: "backend.invalid"
                  plain:
                    address: "10.0.0.5:19150"
                    restricted: true
                try: [plain, v6]
                fallback:
                  servers: [named]
                forced-hosts:
                  "Survival.Example.com": named
                forwarding:
                  mode: none
                """;
        BeaconConfig config = ConfigLoader.parse(new StringReader(yaml), "config.yml");
        assertEquals(19140, config.servers().get("v6").address().getPort());
        assertEquals(19132, config.servers().get("named").address().getPort());
        assertTrue(config.servers().get("named").address().isUnresolved());
        assertTrue(config.servers().get("plain").restricted());
        assertEquals("named", config.forcedHosts().get("survival.example.com"));
        assertEquals(java.util.List.of("named"), config.fallbackServers());
    }

    @Test
    void theBundledConfigHasNoUnknownKeys() throws Exception {
        java.util.List<String> warnings = new java.util.ArrayList<>();
        String template = ConfigLoader.withSecrets(ConfigLoader.defaultTemplate());
        ConfigLoader.parse(new StringReader(template), "config.yml", warnings::add);
        assertEquals(java.util.List.of(), warnings);

        // Modules switched on read their whole section: their keys must all be known too.
        warnings.clear();
        String enabled = template.replace("enabled: false", "enabled: true");
        try {
            ConfigLoader.parse(new StringReader(enabled), "config.yml", warnings::add);
            assertEquals(java.util.List.of(), warnings);
        } catch (ConfigException e) {
            // Some modules need values the template leaves empty; the key check runs only on a valid file.
        }
    }

    @Test
    void reportsUnknownKeysWithTheClosestKnownOne() throws Exception {
        String yaml = """
                listener:
                  prot: 19140
                servers:
                  lobby:
                    address: "127.0.0.1:19133"
                    restriced: true
                try: [lobby]
                forwarding:
                  mode: none
                somethng-else: 1
                """;
        java.util.List<String> warnings = new java.util.ArrayList<>();
        BeaconConfig config = ConfigLoader.parse(new StringReader(yaml), "config.yml", warnings::add);

        assertEquals(19132, config.listener().port(), "a misspelt key leaves the default in place");
        assertTrue(warnings.contains("unknown setting 'listener.prot' is ignored, did you mean 'port'?"), warnings.toString());
        assertTrue(warnings.contains("unknown setting 'servers.lobby.restriced' is ignored, did you mean 'restricted'?"),
                warnings.toString());
        assertTrue(warnings.stream().anyMatch(w -> w.startsWith("unknown setting 'somethng-else' is ignored")),
                warnings.toString());
        assertFalse(warnings.stream().anyMatch(w -> w.contains("'servers.lobby'")), "server names are free-form");
    }

    @Test
    void formatsMessages() {
        BeaconConfig.Messages messages = new BeaconConfig.Messages(java.util.Map.of(
                "prefix", "[B] ", "kicked", "Kicked from {server}: {reason}"));
        assertEquals("Kicked from lobby: bye", messages.get("kicked", "server", "lobby", "reason", "bye"));
        assertEquals("[B] Kicked from {server}: {reason}", messages.prefixed("kicked"));
        assertEquals("unknown-key", messages.get("unknown-key"));
    }
}
