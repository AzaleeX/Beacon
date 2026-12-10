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
    void formatsMessages() {
        BeaconConfig.Messages messages = new BeaconConfig.Messages(java.util.Map.of(
                "prefix", "[B] ", "kicked", "Kicked from {server}: {reason}"));
        assertEquals("Kicked from lobby: bye", messages.get("kicked", "server", "lobby", "reason", "bye"));
        assertEquals("[B] Kicked from {server}: {reason}", messages.prefixed("kicked"));
        assertEquals("unknown-key", messages.get("unknown-key"));
    }
}
