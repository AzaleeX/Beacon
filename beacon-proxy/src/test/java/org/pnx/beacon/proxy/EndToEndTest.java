package org.pnx.beacon.proxy;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioDatagramChannel;
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.protocol.bedrock.BedrockPong;
import org.cloudburstmc.protocol.bedrock.data.CurrentCmdVersion;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.data.PlayStatus;
import org.cloudburstmc.protocol.bedrock.data.auth.PlayerAuthenticationType;
import org.cloudburstmc.protocol.bedrock.data.command.CommandOriginData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandOriginType;
import org.cloudburstmc.protocol.bedrock.data.payload.text.TextPacketBody;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.ClientToServerHandshakePacket;
import org.cloudburstmc.protocol.bedrock.packet.CommandRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket;
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket;
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.PlayStatusPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket;
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.ServerToClientHandshakePacket;
import org.cloudburstmc.protocol.bedrock.packet.SetLocalPlayerAsInitializedPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetTimePacket;
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.cloudburstmc.protocol.bedrock.packet.AvailableCommandsPacket;
import org.cloudburstmc.protocol.bedrock.data.command.CommandData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandOverloadData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandParamData;
import org.cloudburstmc.protocol.bedrock.data.command.CommandPermissionLevel;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.proxy.config.ConfigException;
import org.pnx.beacon.proxy.security.Moderation;
import org.pnx.beacon.proxy.session.TransferTickets;
import org.pnx.beacon.proxy.account.AccountManager;
import org.pnx.beacon.proxy.account.Totp;
import org.pnx.beacon.proxy.session.ProxiedPlayer;
import org.pnx.beacon.proxy.server.BackendServerImpl;
import org.pnx.beacon.forwarding.LinkAuth;
import org.pnx.beacon.api.event.PostOrder;
import org.pnx.beacon.api.event.server.ServerMessageEvent;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import org.cloudburstmc.protocol.bedrock.packet.TransferPacket;
import org.jose4j.json.JsonUtil;
import org.jose4j.jws.JsonWebSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.forwarding.ForwardingCodec;
import org.pnx.beacon.forwarding.ForwardingData;
import org.pnx.beacon.proxy.auth.Crypto;
import org.pnx.beacon.proxy.network.BedrockChannelSetup;
import org.pnx.beacon.proxy.network.BedrockConnection;
import org.pnx.beacon.proxy.network.PacketHandler;
import org.pnx.beacon.proxy.network.ProtocolCodecs;

import javax.crypto.SecretKey;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Runs Beacon against fake RakNet game clients and fake backend servers on localhost: login, encryption
 * on both sides, relaying in both directions, proxy commands, server switching through transfer tickets,
 * fallback after a kick, and shutdown.
 */
class EndToEndTest {

    private static final String SECRET = "end-to-end-test-secret-0123456789";
    /** Protocol PowerNukkitX speaks; the library only knows it as 2192, so this exercises the fallback. */
    private static final int PROTOCOL = 2193;
    private static final Duration WAIT = Duration.ofSeconds(15);

    private final EventLoopGroup group = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
    private final ProtocolCodecs.Codecs codecs = new ProtocolCodecs(true).forProtocol(PROTOCOL).orElseThrow();
    private final List<Channel> channels = new ArrayList<>();
    private BeaconProxy proxy;

    @AfterEach
    void tearDown() {
        if (proxy != null) {
            proxy.shutdown("test finished");
            proxy.awaitShutdown();
        }
        channels.forEach(channel -> channel.close().awaitUninterruptibly(5, TimeUnit.SECONDS));
        group.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitUninterruptibly(5, TimeUnit.SECONDS);
    }

    @Test
    @Timeout(90)
    void playersJoinSwitchServersAndFallBack(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", true);
        FakeBackend games = new FakeBackend("games", false);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, games.port);
        proxy = new BeaconProxy(dir);
        proxy.start();

        // Join: routed to the first server of the "try" list, with the identity forwarded and signed.
        FakeClient first = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, first.await(PlayStatusPacket.class).getStatus());
        assertEquals("lobby".hashCode(), first.await(SetTimePacket.class).getTime());
        Map<String, Object> claims = lobby.logins.poll(WAIT.toSeconds(), TimeUnit.SECONDS);
        assertNotNull(claims, "lobby never received the login");
        ForwardingData forwarded = ForwardingCodec.decode((String) claims.get(ForwardingCodec.CLAIM),
                SECRET.getBytes(StandardCharsets.UTF_8), Duration.ofSeconds(30), System.currentTimeMillis());
        assertEquals("Tester", forwarded.name());
        assertEquals("127.0.0.1", forwarded.address());
        assertEquals("127.0.0.1", claims.get(ForwardingCodec.WATERDOG_IP_CLAIM));
        assertEquals("1.26.50", claims.get("GameVersion"), "client data must reach the server untouched");

        Player player = proxy.getPlayer("Tester").orElseThrow();
        assertEquals("lobby", player.getCurrentServer().orElseThrow().getName());
        assertEquals(PROTOCOL, player.getProtocolVersion());

        // Relay from the client to the server, untouched.
        RequestChunkRadiusPacket radius = new RequestChunkRadiusPacket();
        radius.setChunkRadius(7);
        radius.setMaxChunkRadius(12);
        first.send(radius);
        assertEquals(7, lobby.await(RequestChunkRadiusPacket.class).getChunkRadius());

        // /server is handled by the proxy: the client is sent back to the proxy, never seen by the server.
        first.send(command("/server games"));
        TransferPacket transfer = first.await(TransferPacket.class);
        assertEquals("127.0.0.1", transfer.getServerAddress());
        // The library decodes the u16 port as a signed short.
        assertEquals(proxyPort, transfer.getServerPort() & 0xFFFF);

        FakeClient second = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, second.await(PlayStatusPacket.class).getStatus());
        assertEquals("games".hashCode(), second.await(SetTimePacket.class).getTime());
        assertNotNull(games.logins.poll(WAIT.toSeconds(), TimeUnit.SECONDS));
        assertTrue(lobby.received.stream().noneMatch(p -> p instanceof CommandRequestPacket),
                "proxy commands must not reach the server");
        waitUntil(() -> proxy.getPlayer("Tester").flatMap(Player::getCurrentServer)
                .map(server -> server.getName().equals("games")).orElse(false));
        assertEquals(1, proxy.getPlayerCount());

        // The server kicks the player: fallback moves them back to the lobby with a notice.
        games.kick("Server closing");
        TransferPacket fallback = second.await(TransferPacket.class);
        assertEquals(proxyPort, fallback.getServerPort() & 0xFFFF);

        FakeClient third = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, third.await(PlayStatusPacket.class).getStatus());
        assertEquals("lobby".hashCode(), third.await(SetTimePacket.class).getTime());
        SetLocalPlayerAsInitializedPacket spawned = new SetLocalPlayerAsInitializedPacket();
        spawned.setPlayerID(1);
        third.send(spawned);
        TextBody notice = new TextBody(third.await(TextPacket.class).getBody());
        assertTrue(notice.message.contains("lobby") && notice.message.contains("Server closing"), notice.message);

        // Shutdown tells connected players why they are disconnected.
        Thread.ofVirtual().start(() -> proxy.shutdown("test"));
        assertFalse(third.await(DisconnectPacket.class).getMessages().getMessage().isBlank());
    }

    @Test
    @Timeout(60)
    void playersGoBackToAServerThatWentDownOnceItIsUp(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        FakeBackend games = new FakeBackend("games", false);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, games.port);
        Path config = dir.resolve("config.yml");
        Files.writeString(config, Files.readString(config).replace("transfer:\n", "transfer:\n  mode: reconnect\n"));
        proxy = new BeaconProxy(dir);
        proxy.start();

        FakeClient first = new FakeClient(proxyPort);
        first.await(SetTimePacket.class);
        first.send(command("/server games"));
        first.await(TransferPacket.class);
        FakeClient onGames = new FakeClient(proxyPort);
        assertEquals("games".hashCode(), onGames.await(SetTimePacket.class).getTime());

        // The server shuts down: the player lands on the lobby and is remembered.
        games.kick("Server closed");
        onGames.await(TransferPacket.class);
        FakeClient onLobby = new FakeClient(proxyPort);
        assertEquals("lobby".hashCode(), onLobby.await(SetTimePacket.class).getTime());
        assertEquals(1, proxy.rejoins().size());

        var server = proxy.servers().get("games").orElseThrow();
        server.setStatus(new ServerStatus(ServerStatus.State.OFFLINE, -1, -1, -1, "", System.currentTimeMillis()));
        proxy.rejoins().tick();
        assertTrue(new TextBody(onLobby.await(TextPacket.class).getBody()).message.contains("games"));
        assertEquals(1, proxy.rejoins().size(), "still waiting while the server is down");

        // Back up: the player is sent back to it.
        server.setStatus(new ServerStatus(ServerStatus.State.ONLINE, 1, 0, 10, "", System.currentTimeMillis()));
        proxy.rejoins().tick();
        assertEquals(proxyPort, onLobby.await(TransferPacket.class).getServerPort() & 0xFFFF);
        assertEquals(0, proxy.rejoins().size());
        FakeClient back = new FakeClient(proxyPort);
        assertEquals("games".hashCode(), back.await(SetTimePacket.class).getTime());
    }

    @Test
    @Timeout(60)
    void privateMessagesAndStaffChatReachPlayersOnAnyServer(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        FakeBackend games = new FakeBackend("games", false);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, games.port);
        Path config = dir.resolve("config.yml");
        Files.writeString(config, Files.readString(config) + "permissions:\n  operators: [Tester]\n");
        proxy = new BeaconProxy(dir);
        proxy.start();

        FakeClient tester = new FakeClient(proxyPort);
        tester.await(SetTimePacket.class);
        FakeClient alex = new FakeClient(proxyPort, "Alex");
        alex.await(SetTimePacket.class);

        tester.send(command("/msg alex salut toi"));
        String received = new TextBody(alex.await(TextPacket.class).getBody()).message;
        assertTrue(received.contains("Tester") && received.contains("salut toi"), received);
        assertTrue(new TextBody(tester.await(TextPacket.class).getBody()).message.contains("Alex"));

        alex.send(command("/r bien et toi"));
        assertTrue(new TextBody(tester.await(TextPacket.class).getBody()).message.contains("bien et toi"));

        // Staff chat reaches staff only; a player without the permission cannot use it.
        tester.send(command("/sc reunion"));
        assertTrue(new TextBody(tester.await(TextPacket.class).getBody()).message.contains("reunion"));
        assertTrue(lobby.received.stream().noneMatch(p -> p instanceof CommandRequestPacket),
                "chat commands stay on the proxy");
    }

    private record TextBody(String message) {
        TextBody(TextPacketBody body) {
            this(body.getMessage());
        }
    }

    private static CommandRequestPacket command(String line) {
        CommandRequestPacket packet = new CommandRequestPacket();
        packet.setCommand(line);
        packet.setCommandOrigin(new CommandOriginData(CommandOriginType.PLAYER, UUID.randomUUID(), "", 0L));
        packet.setInternal(false);
        packet.setVersion(CurrentCmdVersion.INITIAL);
        return packet;
    }

    @Test
    @Timeout(60)
    void deadServersAreSkippedAndNeverSwitchedTo(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        int deadPort = freeUdpPort();
        int proxyPort = freeUdpPort();
        // "games" points at a port nothing listens on, and comes first in the try list.
        writeConfig(dir, proxyPort, lobby.port, deadPort, "[games, lobby]");
        proxy = new BeaconProxy(dir);
        proxy.start();

        FakeClient client = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, client.await(PlayStatusPacket.class).getStatus());
        assertEquals("lobby".hashCode(), client.await(SetTimePacket.class).getTime());

        client.send(command("/server games"));
        TextBody answer = new TextBody(client.await(TextPacket.class).getBody());
        while (!answer.message.contains("cannot be reached")) {
            answer = new TextBody(client.await(TextPacket.class).getBody());
        }
        assertTrue(client.received.stream().noneMatch(p -> p instanceof TransferPacket));
        assertEquals("lobby", proxy.getPlayer("Tester").orElseThrow().getCurrentServer().orElseThrow().getName());
    }

    @Test
    @Timeout(60)
    void hugeServerBatchesReachThePlayer(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, freeUdpPort());
        proxy = new BeaconProxy(dir);
        proxy.start();

        FakeClient client = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, client.await(PlayStatusPacket.class).getStatus());
        assertEquals("lobby".hashCode(), client.await(SetTimePacket.class).getTime());

        // PowerNukkitX can send more than the library's 10 MiB in one batch. The proxy must accept it and
        // must not hand the player a batch the client side would refuse.
        int chunks = 12;
        lobby.sendInOneBatch(chunks, 1024 * 1024);
        for (int i = 0; i < chunks; i++) {
            assertEquals(i, client.await(LevelChunkPacket.class).getChunkX());
        }
        assertEquals(1, proxy.getPlayerCount());
    }

    @Test
    @Timeout(60)
    void proxyCommandsShowInGameAndRestartStartsAFreshProxy(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, freeUdpPort());
        proxy = new BeaconProxy(dir);
        proxy.start();

        // The server's command list reaches the player with the proxy commands the player may use.
        FakeClient client = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, client.await(PlayStatusPacket.class).getStatus());
        java.util.Set<String> names = client.await(AvailableCommandsPacket.class).getCommands().stream()
                .map(CommandData::getName).collect(java.util.stream.Collectors.toSet());
        assertTrue(names.containsAll(List.of("pnxcmd", "server", "hub")), names.toString());
        assertFalse(names.contains("end") || names.contains("restart"), names.toString());

        // Restart: players are told, then everything the proxy held is released for the next one.
        BeaconProxy old = proxy;
        Thread.ofVirtual().start(() -> {
            try {
                old.restart("test");
            } catch (ConfigException e) {
                throw new IllegalStateException(e);
            }
        });
        String message = client.await(DisconnectPacket.class).getMessages().getMessage();
        assertTrue(message.contains("restarting"), message);
        old.awaitShutdown();
        assertTrue(old.isRestartRequested());

        proxy = new BeaconProxy(dir);
        proxy.start();
        FakeClient again = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, again.await(PlayStatusPacket.class).getStatus());
    }

    @Test
    @Timeout(60)
    void restartIsRefusedWhenTheConfigIsBroken(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, freeUdpPort());
        proxy = new BeaconProxy(dir);
        proxy.start();

        Files.writeString(dir.resolve("config.yml"), "listener:\n  port: not-a-port\n", StandardCharsets.UTF_8);
        assertThrows(ConfigException.class, () -> proxy.restart("test"));
        assertFalse(proxy.isShuttingDown(), "a refused restart leaves the proxy running");
    }

    @Test
    @Timeout(60)
    void maintenanceEvacuatesServersAndClosesTheNetwork(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        FakeBackend games = new FakeBackend("games", false);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, games.port, "[games, lobby]", """
                permissions:
                  operators: [Admin]
                """);
        proxy = new BeaconProxy(dir);
        proxy.start();

        FakeClient player = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, player.await(PlayStatusPacket.class).getStatus());
        assertEquals("games".hashCode(), player.await(SetTimePacket.class).getTime());

        // Server maintenance: its players are moved to another server.
        proxy.maintenance().setServer(proxy.servers().get("games").orElseThrow(), true, Duration.ZERO);
        assertEquals(proxyPort, player.await(TransferPacket.class).getServerPort() & 0xFFFF);
        FakeClient moved = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, moved.await(PlayStatusPacket.class).getStatus());
        assertEquals("lobby".hashCode(), moved.await(SetTimePacket.class).getTime());
        assertTrue(Files.readString(dir.resolve("maintenance.json")).contains("games"), "the state is saved");

        // Network maintenance after a countdown: announced, then players without the bypass leave.
        proxy.maintenance().setNetwork(true, Duration.ofSeconds(2));
        String countdown = new TextBody(moved.await(TextPacket.class).getBody()).message();
        assertTrue(countdown.contains("Maintenance starts in"), countdown);
        String kicked = moved.await(DisconnectPacket.class).getMessages().getMessage();
        assertTrue(kicked.contains("maintenance"), kicked);

        FakeClient visitor = new FakeClient(proxyPort, "Visitor");
        String refused = visitor.await(DisconnectPacket.class).getMessages().getMessage();
        assertTrue(refused.contains("maintenance"), refused);

        FakeClient admin = new FakeClient(proxyPort, "Admin");
        assertEquals(PlayStatus.LOGIN_SUCCESS, admin.await(PlayStatusPacket.class).getStatus());
        assertEquals("games".hashCode(), admin.await(SetTimePacket.class).getTime(), "operators bypass maintenance");

        proxy.maintenance().setNetwork(false, Duration.ZERO);
        FakeClient after = new FakeClient(proxyPort, "Visitor");
        assertEquals(PlayStatus.LOGIN_SUCCESS, after.await(PlayStatusPacket.class).getStatus());
        assertEquals("lobby".hashCode(), after.await(SetTimePacket.class).getTime(), "games is still in maintenance");
    }

    @Test
    @Timeout(60)
    void bansKeepPlayersAndAddressesOut(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, freeUdpPort());
        proxy = new BeaconProxy(dir);
        proxy.start();

        FakeClient client = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, client.await(PlayStatusPacket.class).getStatus());
        Moderation.Outcome outcome = Moderation.ban(proxy, "Tester", Duration.ofMinutes(5), "cheating", "test");
        assertEquals(List.of("Tester"), outcome.disconnected());
        assertTrue(client.await(DisconnectPacket.class).getMessages().getMessage().contains("cheating"));

        String refused = new FakeClient(proxyPort).await(DisconnectPacket.class).getMessages().getMessage();
        assertTrue(refused.contains("banned") && refused.contains("cheating"), refused);

        assertTrue(proxy.firewall().unban("tester"));
        FakeClient welcome = new FakeClient(proxyPort);
        assertEquals(PlayStatus.LOGIN_SUCCESS, welcome.await(PlayStatusPacket.class).getStatus());

        // An address ban covers every player behind it.
        Moderation.ban(proxy, "127.0.0.0/8", null, "network abuse", "test");
        assertTrue(welcome.await(DisconnectPacket.class).getMessages().getMessage().contains("network abuse"));
        String blocked = new FakeClient(proxyPort, "Other").await(DisconnectPacket.class).getMessages().getMessage();
        assertTrue(blocked.contains("never"), "permanent bans say so: " + blocked);
        assertTrue(Files.readString(dir.resolve("firewall.json")).contains("127.0.0.0/8"));
    }

    @Test
    @Timeout(60)
    void groupsSpreadPlayersAndTheApiSeesEverything(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        FakeBackend games = new FakeBackend("games", false);
        int proxyPort = freeUdpPort();
        int apiPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            apiPort = socket.getLocalPort();
        }
        String token = "api-token-0123456789abcdef";
        writeConfig(dir, proxyPort, lobby.port, games.port, "[arena]", """
                groups:
                  arena: [lobby, games]
                routing:
                  strategy: least-players
                api:
                  enabled: true
                  host: "127.0.0.1"
                  port: %d
                  token: "%s"
                """.formatted(apiPort, token));
        proxy = new BeaconProxy(dir);
        proxy.start();

        HttpClient http = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + apiPort;
        HttpResponse<String> anonymous = http.send(HttpRequest.newBuilder(URI.create(base + "/api/status")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, anonymous.statusCode());

        BlockingQueue<String> events = new LinkedBlockingQueue<>();
        WebSocket socket = http.newWebSocketBuilder().header("Authorization", "Bearer " + token)
                .buildAsync(URI.create("ws://127.0.0.1:" + apiPort + "/api/events"), new WebSocket.Listener() {
                    @Override
                    public java.util.concurrent.CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        events.add(data.toString());
                        webSocket.request(1);
                        return null;
                    }
                }).join();
        assertTrue(nextEvent(events, "hello").contains("\"players\":0"));

        // least-players: the first player goes to the first server, the second to the emptier one.
        FakeClient alpha = new FakeClient(proxyPort, "Alpha");
        assertEquals("lobby".hashCode(), alpha.await(SetTimePacket.class).getTime());
        assertTrue(nextEvent(events, "player_join").contains("Alpha"));
        waitUntil(() -> proxy.getPlayer("Alpha").flatMap(Player::getCurrentServer).isPresent());
        FakeClient beta = new FakeClient(proxyPort, "Beta");
        assertEquals("games".hashCode(), beta.await(SetTimePacket.class).getTime());
        waitUntil(() -> proxy.getPlayer("Beta").flatMap(Player::getCurrentServer).isPresent());

        String players = get(http, base + "/api/players", token);
        assertTrue(players.contains("\"Alpha\"") && players.contains("\"Beta\""), players);
        String servers = get(http, base + "/api/servers", token);
        assertTrue(servers.contains("\"groups\":[\"arena\"]"), servers);
        assertTrue(get(http, base + "/metrics", token).contains("beacon_players 2"));

        String command = post(http, base + "/api/command", token, "{\"command\": \"glist\"}");
        assertTrue(command.contains("Alpha") && command.contains("\"handled\":true"), command);

        String maintenance = post(http, base + "/api/maintenance", token, "{\"enabled\": true, \"server\": \"games\"}");
        assertTrue(maintenance.contains("\"servers\":[\"games\"]"), maintenance);
        assertEquals(proxyPort, beta.await(TransferPacket.class).getServerPort() & 0xFFFF);
        assertTrue(nextEvent(events, "maintenance").contains("games"));
        socket.abort();
    }

    private static String nextEvent(BlockingQueue<String> events, String type) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            String event = events.poll(100, TimeUnit.MILLISECONDS);
            if (event != null && event.contains("\"type\":\"" + type + "\"")) {
                return event;
            }
        }
        return fail("no " + type + " event");
    }

    private static String get(HttpClient http, String url, String token) throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private static String post(HttpClient http, String url, String token, String json) throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    @Test
    @Timeout(60)
    void linkedServersReportHealthTalkAndAreEvacuatedWhenTheyCrash(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        FakeBackend games = new FakeBackend("games", false);
        int proxyPort = freeUdpPort();
        int linkPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            linkPort = socket.getLocalPort();
        }
        writeConfig(dir, proxyPort, lobby.port, games.port, "[games, lobby]", """
                link:
                  enabled: true
                  host: "127.0.0.1"
                  port: %d
                """.formatted(linkPort));
        proxy = new BeaconProxy(dir);
        proxy.start();
        proxy.getDataStore().set("motd", "hello");
        BlockingQueue<ServerMessageEvent> messages = new LinkedBlockingQueue<>();
        proxy.getEventManager().subscribe(null, ServerMessageEvent.class, PostOrder.NORMAL, messages::add);

        // A wrong secret is refused.
        try (FakeLink impostor = new FakeLink(linkPort)) {
            String nonce = impostor.read("challenge").get("nonce").getAsString();
            impostor.hello("games", games.port, LinkAuth.answer("wrong-secret".getBytes(StandardCharsets.UTF_8), nonce, "games", games.port));
            assertTrue(impostor.read("error").get("message").getAsString().contains("secret"));
        }

        FakeClient client = new FakeClient(proxyPort);
        assertEquals("games".hashCode(), client.await(SetTimePacket.class).getTime());
        BackendServerImpl gamesServer = proxy.servers().get("games").orElseThrow();
        waitUntil(() -> gamesServer.getPlayers().size() == 1);

        // Found by its port alone, as when link.server-name is left empty.
        FakeLink link = new FakeLink(linkPort);
        String nonce = link.read("challenge").get("nonce").getAsString();
        link.hello("", games.port, LinkAuth.answer(SECRET.getBytes(StandardCharsets.UTF_8), nonce, "", games.port));
        JsonObject welcome = link.read("welcome");
        assertEquals("games", welcome.get("server").getAsString());
        assertEquals("hello", welcome.getAsJsonObject("data").get("motd").getAsString(), "shared data arrives at once");
        assertTrue(proxy.getMessenger().isLinked(gamesServer));

        link.send("{\"type\":\"health\",\"tps\":19.5,\"tickUsage\":12,\"memoryUsed\":100,\"memoryMax\":400,\"players\":1,\"maxPlayers\":20}");
        waitUntil(() -> gamesServer.getHealth().map(health -> health.tps() == 19.5).orElse(false));
        assertEquals(25.0, gamesServer.getHealth().orElseThrow().memoryPercent());

        link.send("{\"type\":\"message\",\"channel\":\"test:hi\",\"payload\":\"{\\\"n\\\":1}\"}");
        ServerMessageEvent received = messages.poll(WAIT.toSeconds(), TimeUnit.SECONDS);
        assertNotNull(received);
        assertEquals("games", received.server().getName());
        assertEquals("{\"n\":1}", received.payload());

        assertTrue(proxy.getMessenger().dispatchCommand(gamesServer, "say hi"));
        assertEquals("say hi", link.read("command").get("command").getAsString());
        assertTrue(proxy.getMessenger().send(gamesServer, "test:back", "pong"));
        assertEquals("pong", link.read("message").get("payload").getAsString());

        link.send("{\"type\":\"data_set\",\"key\":\"event\",\"value\":\"on\"}");
        assertEquals("on", link.read("data_update").get("value").getAsString(), "servers learn every change");
        assertEquals("on", proxy.getDataStore().get("event").orElseThrow());

        // The link drops but the server still answers: nobody is moved.
        link.close();
        waitUntil(() -> !proxy.getMessenger().isLinked(gamesServer));
        assertTrue(gamesServer.getHealth().isEmpty());
        Thread.sleep(2_000);
        assertTrue(client.received.stream().noneMatch(packet -> packet instanceof TransferPacket));

        // Linked again, then the server dies: its player is moved at once.
        FakeLink again = new FakeLink(linkPort);
        String second = again.read("challenge").get("nonce").getAsString();
        again.hello("games", games.port, LinkAuth.answer(SECRET.getBytes(StandardCharsets.UTF_8), second, "games", games.port));
        again.read("welcome");
        long crashedAt = System.nanoTime();
        games.kill();
        again.close();
        assertEquals(proxyPort, client.await(TransferPacket.class).getServerPort() & 0xFFFF);
        assertTrue(System.nanoTime() - crashedAt < TimeUnit.SECONDS.toNanos(8), "faster than the RakNet timeout");
    }

    /** The Beacon-PNX end of a link, by hand. */
    private static final class FakeLink implements AutoCloseable {
        private final java.net.Socket socket;
        private final java.io.BufferedReader reader;
        private final java.io.Writer writer;

        FakeLink(int port) throws Exception {
            socket = new java.net.Socket(InetAddress.getLoopbackAddress(), port);
            socket.setSoTimeout((int) WAIT.toMillis());
            reader = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            writer = new java.io.OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);
        }

        void send(String line) throws Exception {
            writer.write(line + "\n");
            writer.flush();
        }

        void hello(String server, int port, String answer) throws Exception {
            JsonObject hello = new JsonObject();
            hello.addProperty("type", "hello");
            hello.addProperty("server", server);
            hello.addProperty("port", port);
            hello.addProperty("answer", answer);
            send(hello.toString());
        }

        /** The next message of {@code type}, skipping others. */
        JsonObject read(String type) throws Exception {
            while (true) {
                String line = reader.readLine();
                assertNotNull(line, "link closed while waiting for " + type);
                JsonObject json = com.google.gson.JsonParser.parseString(line).getAsJsonObject();
                if (json.get("type").getAsString().equals(type)) {
                    return json;
                }
            }
        }

        @Override
        public void close() throws Exception {
            socket.close();
        }
    }

    @Test
    @Timeout(60)
    void fullServersQueuePlayersByPriority(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        FakeBackend games = new FakeBackend("games", false, 1);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, games.port, "[lobby]", """
                permissions:
                  default: [beacon.command.server, beacon.command.queue]
                  groups:
                    vip:
                      permissions: [beacon.priority.vip]
                      players: [Vip]
                queue:
                  enabled: true
                  priorities:
                    beacon.priority.vip: 10
                  reserved-slots: 2
                """);
        proxy = new BeaconProxy(dir);
        proxy.start();
        BackendServerImpl gamesServer = proxy.servers().get("games").orElseThrow();

        FakeClient alpha = new FakeClient(proxyPort, "Alpha");
        assertEquals("lobby".hashCode(), alpha.await(SetTimePacket.class).getTime());
        alpha.send(command("/server games"));
        alpha.await(TransferPacket.class);
        FakeClient alphaOnGames = new FakeClient(proxyPort, "Alpha");
        assertEquals("games".hashCode(), alphaOnGames.await(SetTimePacket.class).getTime());
        waitUntil(() -> gamesServer.getPlayers().size() == 1);

        // games holds one player: the others wait, the VIP ahead of whoever came first.
        FakeClient beta = new FakeClient(proxyPort, "Beta");
        assertEquals("lobby".hashCode(), beta.await(SetTimePacket.class).getTime());
        beta.send(command("/server games"));
        String betaQueued = nextText(beta, "queue");
        assertTrue(betaQueued.contains("#1"), betaQueued);

        FakeClient vip = new FakeClient(proxyPort, "Vip");
        assertEquals("lobby".hashCode(), vip.await(SetTimePacket.class).getTime());
        vip.send(command("/server games"));
        String vipQueued = nextText(vip, "queue");
        assertTrue(vipQueued.contains("#1"), "the VIP goes first: " + vipQueued);
        Player betaPlayer = proxy.getPlayer("Beta").orElseThrow();
        assertEquals(2, proxy.queue().position(betaPlayer).orElseThrow());

        // Reserved slots: only players with a priority may use them.
        Player vipPlayer = proxy.getPlayer("Vip").orElseThrow();
        assertTrue(proxy.queue().mayJoinNetwork(vipPlayer, 10));
        assertTrue(proxy.queue().mayJoinNetwork(vipPlayer, 11));
        assertFalse(proxy.queue().mayJoinNetwork(vipPlayer, 12));
        assertFalse(proxy.queue().mayJoinNetwork(betaPlayer, 10));

        // A slot opens: the VIP is sent over, Beta keeps waiting and sees the place.
        proxy.getPlayer("Alpha").orElseThrow().disconnect("bye");
        assertEquals(proxyPort, vip.await(TransferPacket.class).getServerPort() & 0xFFFF);
        // Earlier ticks showed #2/2; the line moves up once the VIP is gone.
        assertTrue(nextText(beta, "#1/1").contains("Queue for"));
        assertTrue(beta.received.stream().noneMatch(packet -> packet instanceof TransferPacket));
    }

    private static String nextText(FakeClient client, String containing) throws InterruptedException {
        while (true) {
            // Colour codes stripped, so "#1/1" matches "§f#1§7/§f1".
            String message = new TextBody(client.await(TextPacket.class).getBody()).message().replaceAll("§.", "");
            if (message.contains(containing)) {
                return message;
            }
        }
    }

    @Test
    @Timeout(60)
    void whitelistAndTwoFactorAuthentication(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, freeUdpPort(), "[lobby]", """
                permissions:
                  default: [beacon.command.server, beacon.command.hub]
                  groups:
                    staff:
                      permissions: [beacon.2fa.required, beacon.command.glist]
                      players: [Mod]
                accounts:
                  two-factor-permission: "beacon.2fa.required"
                """);
        proxy = new BeaconProxy(dir);
        proxy.start();

        // Network whitelist.
        proxy.accounts().setWhitelistEnabled(true);
        String refused = new FakeClient(proxyPort, "Stranger").await(DisconnectPacket.class).getMessages().getMessage();
        assertTrue(refused.contains("whitelisted"), refused);
        proxy.accounts().whitelistAdd("Stranger");
        proxy.accounts().whitelistAdd("Mod");
        FakeClient stranger = new FakeClient(proxyPort, "Stranger");
        assertEquals(PlayStatus.LOGIN_SUCCESS, stranger.await(PlayStatusPacket.class).getStatus());

        // Staff must set up two-factor authentication; until then commands stay on the proxy.
        FakeClient mod = new FakeClient(proxyPort, "Mod");
        assertEquals("lobby".hashCode(), mod.await(SetTimePacket.class).getTime());
        assertTrue(nextText(mod, "requires two-factor").contains("/2fa setup"));
        ProxiedPlayer modPlayer = (ProxiedPlayer) proxy.getPlayer("Mod").orElseThrow();
        assertTrue(modPlayer.isLocked());
        assertFalse(modPlayer.hasPermission("beacon.command.glist"), "no rights while locked");

        mod.send(command("/glist"));
        nextText(mod, "Verify your account first");
        assertTrue(lobby.received.stream().noneMatch(packet -> packet instanceof CommandRequestPacket));

        mod.send(command("/2fa setup"));
        String setup = nextText(mod, "authenticator app");
        java.util.regex.Matcher key = java.util.regex.Pattern.compile("((?:[A-Z2-7]{4} ?){8})").matcher(setup);
        assertTrue(key.find(), setup);
        String secret = key.group(1).replace(" ", "");
        mod.send(command("/2fa confirm 000000"));
        nextText(mod, "Wrong code");
        mod.send(command("/2fa confirm " + Totp.code(secret, System.currentTimeMillis())));
        nextText(mod, "Account verified");
        assertFalse(modPlayer.isLocked());
        assertTrue(modPlayer.hasPermission("beacon.command.glist"));

        // Same address: trusted for a while, no code asked.
        FakeClient back = new FakeClient(proxyPort, "Mod");
        assertEquals("lobby".hashCode(), back.await(SetTimePacket.class).getTime());
        waitUntil(() -> proxy.getPlayer("Mod").map(player -> player != modPlayer).orElse(false));
        assertFalse(((ProxiedPlayer) proxy.getPlayer("Mod").orElseThrow()).isLocked());

        // Accounts remember players across the network.
        AccountManager.Account account = proxy.accounts().find("Mod").orElseThrow();
        assertEquals("lobby", account.lastServer);
        assertTrue(account.hasTwoFactor());
        proxy.accounts().saveIfChanged();
        String saved = Files.readString(dir.resolve("accounts.json"));
        assertTrue(saved.contains("\"Stranger\"") && saved.contains("totpSecret"), saved);
        assertTrue(proxy.accounts().reset("Mod"));
        assertFalse(proxy.accounts().find("Mod").orElseThrow().hasTwoFactor());
    }

    @Test
    @Timeout(60)
    void countriesAndAttackModeKeepStrangersOut(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        int proxyPort = freeUdpPort();
        Files.writeString(dir.resolve("countries.csv"), "127.0.0.0,127.255.255.255,ZZ\n");
        writeConfig(dir, proxyPort, lobby.port, freeUdpPort(), "[lobby]", """
                firewall:
                  geo:
                    country-database: "countries.csv"
                    deny-countries: [ZZ]
                """);
        proxy = new BeaconProxy(dir);
        proxy.start();
        waitUntil(() -> proxy.shield().hasCountries());
        String blocked = new FakeClient(proxyPort).await(DisconnectPacket.class).getMessages().getMessage();
        assertTrue(blocked.contains("country"), blocked);

        // Same proxy files, no country rule: attack mode only lets known players in.
        Thread.ofVirtual().start(() -> proxy.shutdown("test")).join();
        writeConfig(dir, proxyPort, lobby.port, freeUdpPort(), "[lobby]", "");
        proxy = new BeaconProxy(dir);
        proxy.start();
        FakeClient regular = new FakeClient(proxyPort, "Regular");
        assertEquals(PlayStatus.LOGIN_SUCCESS, regular.await(PlayStatusPacket.class).getStatus());
        proxy.shield().antiBot().setForced(true);
        String stranger = new FakeClient(proxyPort, "Newcomer").await(DisconnectPacket.class).getMessages().getMessage();
        assertTrue(stranger.contains("attack"), stranger);
        FakeClient again = new FakeClient(proxyPort, "Regular");
        assertEquals(PlayStatus.LOGIN_SUCCESS, again.await(PlayStatusPacket.class).getStatus(), "known players still join");
    }

    @Test
    @Timeout(90)
    void proxiesInAClusterShareEverything(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        FakeBackend games = new FakeBackend("games", false);
        int portA = freeUdpPort();
        int portB = freeUdpPort();
        int clusterA = freeTcpPort();
        int clusterB = freeTcpPort();
        String cluster = """
                cluster:
                  enabled: true
                  name: "%s"
                  host: "127.0.0.1"
                  port: %d
                  secret: "%s"
                  peers: ["127.0.0.1:%d"]
                nethernet:
                  enabled: false
                """;
        Path dirA = Files.createDirectories(dir.resolve("a"));
        Path dirB = Files.createDirectories(dir.resolve("b"));
        writeConfig(dirA, portA, lobby.port, games.port, "[lobby]",
                cluster.formatted("alpha", clusterA, "cluster-secret-0123456789", clusterB));
        writeConfig(dirB, portB, lobby.port, games.port, "[lobby]",
                cluster.formatted("beta", clusterB, "cluster-secret-0123456789", clusterA));
        proxy = new BeaconProxy(dirA);
        proxy.start();
        BeaconProxy other = new BeaconProxy(dirB);
        other.start();
        try {
            waitUntil(() -> proxy.cluster().liveNodes().size() == 1 && other.cluster().liveNodes().size() == 1);
            assertEquals("beta", proxy.cluster().liveNodes().getFirst().name());

            // Players are seen across proxies.
            FakeClient onA = new FakeClient(portA, "Steve");
            assertEquals("lobby".hashCode(), onA.await(SetTimePacket.class).getTime());
            waitUntil(() -> other.cluster().findRemote("Steve").map(player -> "lobby".equals(player.server())).orElse(false));
            assertEquals(1, other.networkPlayerCount());
            assertEquals("alpha", other.cluster().findRemote("Steve").orElseThrow().proxy());

            // Bans, maintenance, shared data and switch tickets made on one proxy reach the other.
            Moderation.ban(proxy, "Griefer", null, "griefing", "test");
            proxy.maintenance().setServer(proxy.servers().get("games").orElseThrow(), true, Duration.ZERO);
            proxy.getDataStore().set("event", "on");
            proxy.tickets().issue("name:alex@1.2.3.4", new TransferTickets.Ticket("games", null, System.currentTimeMillis() + 30_000));
            waitUntil(() -> other.firewall().findBan("Griefer", null).isPresent()
                    && other.maintenance().isServer("games")
                    && other.getDataStore().get("event").isPresent()
                    && other.tickets().has("name:alex@1.2.3.4"));
            proxy.firewall().unban("Griefer");
            waitUntil(() -> other.firewall().findBan("Griefer", null).isEmpty());

            // The same player logging in on the other proxy closes the first session.
            FakeClient onB = new FakeClient(portB, "Steve");
            assertEquals(PlayStatus.LOGIN_SUCCESS, onB.await(PlayStatusPacket.class).getStatus());
            String closed = onA.await(DisconnectPacket.class).getMessages().getMessage();
            assertTrue(closed.contains("another location"), closed);

            // A proxy with another secret is kept out.
            try (java.net.Socket intruder = new java.net.Socket(InetAddress.getLoopbackAddress(), clusterA)) {
                java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                        intruder.getInputStream(), StandardCharsets.UTF_8));
                reader.readLine();
                intruder.getOutputStream().write("{\"type\":\"hello\",\"name\":\"evil\",\"answer\":\"x\"}\n"
                        .getBytes(StandardCharsets.UTF_8));
                assertTrue(reader.readLine().contains("wrong cluster secret"));
            }
        } finally {
            Thread.ofVirtual().start(() -> other.shutdown("test")).join();
        }
    }

    private static int freeTcpPort() throws Exception {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    @Test
    @Timeout(90)
    void autoScalingStartsAndStopsServers(@TempDir Path dir) throws Exception {
        int proxyPort = freeUdpPort();
        int firstPort = freeUdpPort();
        writeConfig(dir, proxyPort, freeUdpPort(), freeUdpPort(), "[arena]", """
                scaling:
                  enabled: true
                  check-interval: 1
                  groups:
                    arena:
                      command: [fake]
                      host: "127.0.0.1"
                      ports: "%d-%d"
                      min: 1
                      max: 2
                      scale-up-at: 0.5
                      idle-seconds: 10
                      players-per-server: 2
                """.formatted(firstPort, firstPort + 20));
        Map<String, FakeBackend> started = new java.util.concurrent.ConcurrentHashMap<>();
        proxy = new BeaconProxy(dir);
        proxy.setServerLauncher((group, name, port) -> {
            FakeBackend backend;
            try {
                backend = new FakeBackend(name, false, 0, port);
            } catch (Exception e) {
                throw new java.io.IOException(e);
            }
            started.put(name, backend);
            return new org.pnx.beacon.proxy.scaling.ServerLauncher.Instance() {
                @Override
                public void stop(long graceMillis) {
                    backend.kill();
                }

                @Override
                public boolean isAlive() {
                    return backend.serverChannel.isOpen();
                }
            };
        });
        proxy.start();

        // The minimum is started and joins the group once it answers.
        waitUntil(() -> proxy.servers().get("arena-1").isPresent());
        FakeClient alpha = new FakeClient(proxyPort, "Alpha");
        assertEquals("arena-1".hashCode(), alpha.await(SetTimePacket.class).getTime());

        // Half the capacity in use: a second server is started, and the next player lands there.
        waitUntil(() -> proxy.servers().get("arena-2").isPresent());
        FakeClient beta = new FakeClient(proxyPort, "Beta");
        assertEquals("arena-2".hashCode(), beta.await(SetTimePacket.class).getTime());
        waitUntil(() -> proxy.servers().get("arena-2").orElseThrow().getPlayers().size() == 1);

        // Empty for idle-seconds: stopped, but never below the minimum.
        proxy.getPlayer("Beta").orElseThrow().disconnect("bye");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (proxy.servers().get("arena-2").isPresent() && System.nanoTime() < deadline) {
            Thread.sleep(200);
        }
        assertTrue(proxy.servers().get("arena-2").isEmpty(), "the idle server was stopped");
        assertFalse(started.get("arena-2").serverChannel.isOpen());
        assertTrue(proxy.servers().get("arena-1").isPresent(), "the minimum stays");
    }

    @Test
    @Timeout(90)
    void fastSwitchKeepsTheConnectionAndFallsBackWhenItMust(@TempDir Path dir) throws Exception {
        FakeBackend lobby = new FakeBackend("lobby", false);
        FakeBackend games = new FakeBackend("games", false);
        lobby.startGameId = 1;
        games.startGameId = 7;
        int proxyPort = freeUdpPort();
        writeConfig(dir, proxyPort, lobby.port, games.port, "[lobby]");
        Path config = dir.resolve("config.yml");
        Files.writeString(config, Files.readString(config).replace("fast-timeout: 10", "fast-timeout: 3"));
        proxy = new BeaconProxy(dir);
        proxy.start();

        FakeClient client = new FakeClient(proxyPort);
        assertEquals(1, client.await(org.cloudburstmc.protocol.bedrock.packet.StartGamePacket.class).getRuntimeID());

        // Same connection, new server: no transfer, the client is moved into the new world.
        client.send(command("/server games"));
        org.cloudburstmc.protocol.bedrock.packet.SetLocalPlayerAsInitializedPacket spawned =
                games.await(org.cloudburstmc.protocol.bedrock.packet.SetLocalPlayerAsInitializedPacket.class);
        assertEquals(7, spawned.getPlayerID(), "the server is told its own id for the player");
        // Same dimension on both servers: through the nether and back, as WaterdogPE does, to reload the world.
        var firstChange = client.await(org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket.class);
        var secondChange = client.await(org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket.class);
        assertEquals(1, firstChange.getDimension().getValue());
        assertEquals(0, secondChange.getDimension().getValue());
        PlayStatus status;
        do {
            status = client.await(PlayStatusPacket.class).getStatus();
        } while (status != PlayStatus.PLAYER_SPAWN);
        org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket teleport =
                client.await(org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket.class);
        assertEquals(1, teleport.getPlayerRuntimeID(), "the client keeps its own id");
        assertTrue(client.received.stream().noneMatch(packet -> packet instanceof TransferPacket));
        waitUntil(() -> proxy.getPlayer("Tester").flatMap(Player::getCurrentServer)
                .map(server -> server.getName().equals("games")).orElse(false));

        // Ids are swapped both ways from now on.
        org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket fromServer = new org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket();
        fromServer.setPlayerRuntimeID(7);
        fromServer.setPosition(org.cloudburstmc.math.vector.Vector3f.ZERO);
        fromServer.setRotation(org.cloudburstmc.math.vector.Vector3f.ZERO);
        fromServer.setPositionMode(org.cloudburstmc.protocol.bedrock.data.payload.move.PositionMode.NORMAL);
        games.current.channel().eventLoop().execute(() -> games.current.sendImmediately(fromServer));
        long seen = -1;
        while (seen != 1) {
            seen = client.await(org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket.class).getPlayerRuntimeID();
        }
        org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket fromClient = new org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket();
        fromClient.setPlayerRuntimeID(1);
        fromClient.setPosition(org.cloudburstmc.math.vector.Vector3f.ZERO);
        fromClient.setRotation(org.cloudburstmc.math.vector.Vector3f.ZERO);
        fromClient.setPositionMode(org.cloudburstmc.protocol.bedrock.data.payload.move.PositionMode.NORMAL);
        client.send(fromClient);
        assertEquals(7, games.await(org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket.class).getPlayerRuntimeID());

        // A server that never sends its world: after fast-timeout the classic switch takes over.
        lobby.startGameId = -1;
        client.send(command("/server lobby"));
        assertEquals(proxyPort, client.await(TransferPacket.class).getServerPort() & 0xFFFF);
    }

    /** The StartGame PowerNukkitX 3.0.5 really sends, captured once, with the ids of this test. */
    private static org.cloudburstmc.protocol.bedrock.packet.StartGamePacket realStartGame(long id) {
        try (java.io.InputStream in = EndToEndTest.class.getResourceAsStream("/pnx-startgame-2193.bin")) {
            org.cloudburstmc.protocol.bedrock.codec.BedrockCodec codec = new ProtocolCodecs(true).forProtocol(PROTOCOL).orElseThrow().full();
            int packetId = codec.getPacketDefinition(org.cloudburstmc.protocol.bedrock.packet.StartGamePacket.class).getId();
            var start = (org.cloudburstmc.protocol.bedrock.packet.StartGamePacket) codec.tryDecode(codec.createHelper(),
                    io.netty.buffer.Unpooled.wrappedBuffer(in.readAllBytes()), packetId,
                    org.cloudburstmc.protocol.bedrock.data.PacketRecipient.CLIENT);
            start.setRuntimeID(id);
            start.setEntityID(id);
            return start;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeConfig(Path dir, int proxyPort, int lobbyPort, int gamesPort) throws Exception {
        writeConfig(dir, proxyPort, lobbyPort, gamesPort, "[lobby]");
    }

    private static void writeConfig(Path dir, int proxyPort, int lobbyPort, int gamesPort, String tryList)
            throws Exception {
        writeConfig(dir, proxyPort, lobbyPort, gamesPort, tryList, "");
    }

    private static void writeConfig(Path dir, int proxyPort, int lobbyPort, int gamesPort, String tryList, String extra)
            throws Exception {
        Files.writeString(dir.resolve("config.yml"), """
                listener:
                  host: "127.0.0.1"
                  port: %d
                  max-players: 10
                online-mode: false
                encryption: true
                servers:
                  lobby:
                    address: "127.0.0.1:%d"
                  games:
                    address: "127.0.0.1:%d"
                try: %s
                fallback:
                  enabled: true
                  servers: [lobby, games]
                forwarding:
                  mode: beacon
                  secret: "%s"
                transfer:
                  public-address: "127.0.0.1:%d"
                network:
                  threads: 2
                  native-transport: false
                  connect-timeout: 1500
                security:
                  max-connections-per-ip: 0
                  logins-per-minute: 0
                health-check:
                  enabled: false
                  timeout: 1500
                """.formatted(proxyPort, lobbyPort, gamesPort, tryList, SECRET, proxyPort)
                + (extra.contains("link:") ? "" : "link:\n  enabled: false\n")
                // NetherNet would take TCP 19132, which a Beacon running on this machine may hold.
                + (extra.contains("nethernet:") ? "" : "nethernet:\n  enabled: false\n") + extra, StandardCharsets.UTF_8);
    }

    private static int freeUdpPort() throws Exception {
        try (DatagramSocket socket = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("condition not met in time");
            }
            Thread.sleep(20);
        }
    }

    private static <T> T await(BlockingQueue<BedrockPacket> queue, Class<T> type) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (true) {
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                fail("no " + type.getSimpleName() + " received; got " + queue);
            }
            BedrockPacket packet = queue.poll(left, TimeUnit.NANOSECONDS);
            if (type.isInstance(packet)) {
                return type.cast(packet);
            }
        }
    }

    /** A minimal game server: answers the login (optionally encrypted) and records what it receives. */
    private final class FakeBackend {

        final BlockingQueue<Map<String, Object>> logins = new LinkedBlockingQueue<>();
        final BlockingQueue<BedrockPacket> received = new LinkedBlockingQueue<>();
        final String name;
        final boolean encrypt;
        final int port;
        final Channel serverChannel;
        volatile BedrockConnection current;
        /** Entity id sent in a real StartGame after the login; -1 sends none. */
        volatile long startGameId = -1;

        FakeBackend(String name, boolean encrypt) throws Exception {
            this(name, encrypt, 10);
        }

        FakeBackend(String name, boolean encrypt, int maxPlayers) throws Exception {
            this(name, encrypt, maxPlayers, 0);
        }

        FakeBackend(String name, boolean encrypt, int maxPlayers, int port) throws Exception {
            this.name = name;
            this.encrypt = encrypt;
            BedrockPong pong = new BedrockPong().edition("MCPE").motd(name).subMotd(name).playerCount(0)
                    .maximumPlayerCount(maxPlayers).gameType("Survival").protocolVersion(PROTOCOL).version("1.26.50")
                    .ipv4Port(0).ipv6Port(0).nintendoLimited(false);
            Channel channel = new ServerBootstrap()
                    .channelFactory(RakChannelFactory.server(NioDatagramChannel.class))
                    .group(group)
                    .option(RakChannelOption.RAK_ADVERTISEMENT, pong.toByteBuf())
                    .option(RakChannelOption.RAK_SUPPORTED_PROTOCOLS, new int[]{codecs.raknetVersion()})
                    .childHandler(new BedrockChannelSetup(true, "fake-" + name + "/", codecs.full(), codecs.full(),
                            connection -> connection.setHandler(new Side(connection))))
                    .bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port))
                    .syncUninterruptibly()
                    .channel();
            channels.add(channel);
            this.serverChannel = channel;
            this.port = ((InetSocketAddress) channel.localAddress()).getPort();
        }

        /** Stops answering anything, like a crashed server. */
        void kill() {
            serverChannel.close().syncUninterruptibly();
        }

        <T> T await(Class<T> type) throws InterruptedException {
            return EndToEndTest.await(received, type);
        }

        void sendInOneBatch(int count, int size) {
            BedrockConnection connection = current;
            int id = codecs.full().getPacketDefinition(LevelChunkPacket.class).getId();
            connection.channel().eventLoop().execute(() -> {
                for (int i = 0; i < count; i++) {
                    LevelChunkPacket chunk = new LevelChunkPacket();
                    chunk.setChunkX(i);
                    chunk.setDimension(org.cloudburstmc.protocol.bedrock.data.payload.common.DimensionType.from(0));
                    chunk.setSerializedChunkData(io.netty.buffer.Unpooled.wrappedBuffer(new byte[size]));
                    // Straight to the pipeline: a single flush makes a single batch.
                    connection.channel().write(BedrockPacketWrapper.create(id, 0, 0, chunk, null));
                }
                connection.channel().flush();
            });
        }

        void kick(String reason) {
            BedrockConnection connection = current;
            connection.channel().eventLoop().execute(() -> connection.disconnect(reason));
        }

        private final class Side implements PacketHandler {
            private final BedrockConnection connection;

            Side(BedrockConnection connection) {
                this.connection = connection;
            }

            @Override
            public void handle(BedrockPacketWrapper wrapper) throws Exception {
                BedrockPacket packet = wrapper.getPacket();
                if (packet instanceof RequestNetworkSettingsPacket) {
                    NetworkSettingsPacket settings = new NetworkSettingsPacket();
                    settings.setCompressionAlgorithm(PacketCompressionAlgorithm.ZLIB);
                    settings.setCompressionThreshold(1);
                    connection.sendImmediately(settings);
                    connection.setCompression(PacketCompressionAlgorithm.ZLIB);
                } else if (packet instanceof LoginPacket login) {
                    assertEquals(PlayerAuthenticationType.SELF_SIGNED, login.getAuthenticationType());
                    JsonWebSignature chain = new JsonWebSignature();
                    chain.setCompactSerialization(login.getChain().getFirst());
                    String identityKey = (String) JsonUtil.parseJson(chain.getUnverifiedPayload()).get("identityPublicKey");
                    JsonWebSignature client = new JsonWebSignature();
                    client.setCompactSerialization(login.getClientJwt());
                    client.setKey(Crypto.parsePublicKey(identityKey));
                    assertTrue(client.verifySignature(), "client data must be signed by the chain's key");
                    logins.add(JsonUtil.parseJson(client.getPayload()));
                    if (encrypt) {
                        KeyPair keyPair = Crypto.generateKeyPair();
                        byte[] salt = Crypto.randomSalt();
                        SecretKey key = Crypto.deriveKey(keyPair.getPrivate(), Crypto.parsePublicKey(identityKey), salt);
                        ServerToClientHandshakePacket handshake = new ServerToClientHandshakePacket();
                        handshake.setHandshakeWebToken(Crypto.createHandshakeJwt(keyPair, salt));
                        connection.sendImmediately(handshake);
                        connection.enableEncryption(key);
                    } else {
                        loginSuccess();
                    }
                } else if (packet instanceof ClientToServerHandshakePacket) {
                    loginSuccess();
                } else {
                    if (packet instanceof org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket && startGameId >= 0) {
                        PlayStatusPacket spawn = new PlayStatusPacket();
                        spawn.setStatus(PlayStatus.PLAYER_SPAWN);
                        connection.sendImmediately(spawn);
                    }
                    received.add(packet);
                }
            }

            private void loginSuccess() {
                current = connection;
                PlayStatusPacket status = new PlayStatusPacket();
                status.setStatus(PlayStatus.LOGIN_SUCCESS);
                connection.send(status);
                SetTimePacket time = new SetTimePacket();
                time.setTime(name.hashCode());
                connection.send(time);
                AvailableCommandsPacket commands = new AvailableCommandsPacket();
                commands.getCommands().add(new CommandData("pnxcmd", "A server command",
                        java.util.EnumSet.noneOf(CommandData.Flag.class), CommandPermissionLevel.ANY, null, List.of(),
                        new CommandOverloadData[]{new CommandOverloadData(false, new CommandParamData[0])}));
                connection.send(commands);
                if (startGameId >= 0) {
                    connection.send(realStartGame(startGameId));
                }
                connection.flush();
            }
        }
    }

    /** A minimal game client logging in offline with a self-signed identity. */
    private final class FakeClient {

        final BlockingQueue<BedrockPacket> received = new LinkedBlockingQueue<>();
        final KeyPair keyPair = Crypto.generateKeyPair();
        final int proxyPort;
        final String name;
        volatile BedrockConnection connection;

        FakeClient(int proxyPort) {
            this(proxyPort, "Tester");
        }

        FakeClient(int proxyPort, String name) {
            this.proxyPort = proxyPort;
            this.name = name;
            Channel channel = new Bootstrap()
                    .group(group)
                    .channelFactory(RakChannelFactory.client(NioDatagramChannel.class))
                    .option(RakChannelOption.RAK_PROTOCOL_VERSION, codecs.raknetVersion())
                    .handler(new BedrockChannelSetup(false, "fake-client/", codecs.full(), codecs.full(), connection -> {
                        this.connection = connection;
                        connection.setHandler(new Side(connection));
                    }))
                    .connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), proxyPort))
                    .syncUninterruptibly()
                    .channel();
            channels.add(channel);
            RequestNetworkSettingsPacket request = new RequestNetworkSettingsPacket();
            request.setClientNetworkVersion(PROTOCOL);
            send(request);
        }

        void send(BedrockPacket packet) {
            BedrockConnection target = connection;
            target.channel().eventLoop().execute(() -> target.sendImmediately(packet));
        }

        <T> T await(Class<T> type) throws InterruptedException {
            return EndToEndTest.await(received, type);
        }

        private LoginPacket login() {
            String publicKey = Crypto.encodePublicKey(keyPair.getPublic());
            long now = System.currentTimeMillis() / 1000;
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("displayName", name);
            extra.put("identity", UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString());
            extra.put("XUID", "");
            Map<String, Object> chain = new LinkedHashMap<>();
            chain.put("extraData", extra);
            chain.put("identityPublicKey", publicKey);
            chain.put("nbf", now - 60);
            chain.put("exp", now + 3600);
            Map<String, Object> client = new LinkedHashMap<>();
            client.put("ServerAddress", "127.0.0.1:" + proxyPort);
            client.put("DeviceOS", 7);
            client.put("GameVersion", "1.26.50");

            LoginPacket login = new LoginPacket();
            login.setClientNetworkVersion(PROTOCOL);
            login.setAuthenticationType(PlayerAuthenticationType.SELF_SIGNED);
            login.setChain(List.of(Crypto.sign(keyPair, chain)));
            login.setClientJwt(Crypto.sign(keyPair, client));
            return login;
        }

        private final class Side implements PacketHandler {
            private final BedrockConnection connection;

            Side(BedrockConnection connection) {
                this.connection = connection;
            }

            @Override
            public void handle(BedrockPacketWrapper wrapper) throws Exception {
                BedrockPacket packet = wrapper.getPacket();
                if (packet instanceof NetworkSettingsPacket settings) {
                    connection.setCompression(settings.getCompressionAlgorithm());
                    connection.sendImmediately(login());
                } else if (packet instanceof ServerToClientHandshakePacket handshake) {
                    Crypto.Handshake parsed = Crypto.readHandshakeJwt(handshake.getHandshakeWebToken());
                    connection.enableEncryption(Crypto.deriveKey(keyPair.getPrivate(), parsed.serverKey(), parsed.salt()));
                    connection.sendImmediately(new ClientToServerHandshakePacket());
                } else {
                    if (packet instanceof org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket) {
                        // Like the game: the dimension change is loaded, tell the server.
                        org.cloudburstmc.protocol.bedrock.packet.PlayerActionPacket done =
                                new org.cloudburstmc.protocol.bedrock.packet.PlayerActionPacket();
                        done.setAction(org.cloudburstmc.protocol.bedrock.data.PlayerActionType.CHANGE_DIMENSION_ACK);
                        done.setBlockPosition(org.cloudburstmc.math.vector.Vector3i.ZERO);
                        done.setResultPos(org.cloudburstmc.math.vector.Vector3i.ZERO);
                        connection.sendImmediately(done);
                    }
                    received.add(packet);
                }
            }
        }
    }
}
