package org.pnx.beacon.proxy.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pnx.beacon.api.server.ServerTransport;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SetupWizardTest {

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    private boolean run(Path config, String... lines) throws Exception {
        BufferedReader in = new BufferedReader(new StringReader(String.join("\n", lines) + "\n"));
        SetupWizard wizard = new SetupWizard(in, new PrintStream(output, true, StandardCharsets.UTF_8), null, false, null);
        return wizard.run(config);
    }

    private String printed() {
        return output.toString(StandardCharsets.UTF_8);
    }

    @Test
    void enterEverywhereWritesTheDefaultsThatStart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.yml");
        assertTrue(run(file, "", "", "", "", "", "", "", "", "", "", "", "", ""));
        BeaconConfig config = ConfigLoader.load(file);
        assertEquals(19132, config.listener().port());
        assertEquals(List.of("lobby"), config.tryServers());
        assertEquals(ServerTransport.RAKNET, config.servers().get("lobby").transport());
        assertFalse(config.api().enabled());
        try (var files = Files.list(dir)) {
            assertFalse(files.anyMatch(f -> f.getFileName().toString().endsWith(".tmp")), "the temporary file is moved into place");
        }
    }

    @Test
    void everyAnswerIsCheckedAndCanBeRevised(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.yml");
        Files.writeString(file, "old: config\n");
        assertTrue(run(file,
                // Network
                "70000", "19140", "§aMy §fNetwork", "lots", "100",
                // Servers: lobby over NetherNet, a duplicate name, the proxy's own port, then games
                "", "", "2", "", "y",
                "Lobby", "Games", "127.0.0.1:19140", "nowhere", "", "nethernet", "y", "n",
                "2",
                // Security: back to the servers, keep them, arrival lobby again
                "", "<", "", "lobby", "", "beacon",
                // Storage, API
                "sqlite", "data.db", "y", "8090",
                // Review: change the network step, then write
                "1", "19150", "", "", "maybe", "",
                ""));
        BeaconConfig config = ConfigLoader.load(file);
        assertEquals(19150, config.listener().port());
        assertEquals("§aMy §fNetwork", config.listener().motd());
        assertEquals(100, config.listener().maxPlayers());
        assertEquals(List.of("lobby"), config.tryServers());
        assertEquals(ServerTransport.NETHERNET, config.servers().get("lobby").transport());
        assertEquals(ServerTransport.NETHERNET, config.servers().get("games").transport());
        assertTrue(config.servers().get("games").restricted());
        assertEquals(19134, config.servers().get("games").address().getPort());
        assertEquals("sqlite", config.database().type());
        assertEquals("data.db", config.database().file());
        assertTrue(config.api().enabled());
        assertEquals(8090, config.api().port());
        assertEquals(19150, config.netherNet().port(), "NetherNet signaling follows the listener port");
        assertEquals("old: config\n", Files.readString(dir.resolve("config.yml.bak")));
        String printed = printed();
        assertTrue(printed.contains("Give a number from 1 to 65535."));
        assertTrue(printed.contains("There is already a server named lobby."));
        assertTrue(printed.contains("Port 19140 is the proxy's own"));
        assertTrue(printed.contains("Write it host:port"));
        assertTrue(printed.contains(config.forwarding().secret()), "the secret to copy into Beacon-PNX is shown");
        assertTrue(Files.readString(file).contains("# Groups of servers that do the same job"), "comments are kept");
    }

    @Test
    void quittingOrClosingTheInputWritesNothing(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.yml");
        assertFalse(run(file, "19132", "q"));
        assertFalse(Files.exists(file));
        assertTrue(printed().contains("nothing was written"));
        assertFalse(run(file, "", ""));
        assertFalse(Files.exists(file));
    }

    @Test
    void questionMarkExplains(@TempDir Path dir) throws Exception {
        run(dir.resolve("config.yml"), "?", "q");
        assertTrue(printed().contains("Open both in your firewall"));
    }

    @Test
    void symbolsFitTheConsole() {
        assertEquals(SetupWizard.Glyphs.UNICODE, SetupWizard.Glyphs.of(StandardCharsets.UTF_8));
        assertEquals(SetupWizard.Glyphs.BASIC, SetupWizard.Glyphs.of(java.nio.charset.Charset.forName("IBM850")));
        assertEquals(SetupWizard.Glyphs.BASIC, SetupWizard.Glyphs.of(java.nio.charset.Charset.forName("IBM437")));
        assertEquals(SetupWizard.Glyphs.ASCII, SetupWizard.Glyphs.of(StandardCharsets.US_ASCII));
    }

    @Test
    void addresses() {
        assertNotNull(SetupWizard.parseAddress("127.0.0.1:19133"));
        assertNotNull(SetupWizard.parseAddress("[::1]:19133"));
        assertNull(SetupWizard.parseAddress("127.0.0.1"));
        assertNull(SetupWizard.parseAddress("127.0.0.1:0"));
        assertNull(SetupWizard.parseAddress(":19133"));
        assertNotNull(SetupWizard.addressError("localhost:19132", 19132));
        assertNull(SetupWizard.addressError("10.0.0.5:19132", 19132), "another machine may use the same port");
    }

    @Test
    void writerQuotesWhatItWrites() throws Exception {
        SetupAnswers answers = new SetupAnswers();
        answers.motd = "Say \"hi\" \\ there";
        String content = ConfigWriter.render(answers, ConfigLoader.withSecrets(ConfigLoader.defaultTemplate()));
        assertEquals("Say \"hi\" \\ there", ConfigLoader.parse(new StringReader(content), "test").listener().motd());
    }
}
