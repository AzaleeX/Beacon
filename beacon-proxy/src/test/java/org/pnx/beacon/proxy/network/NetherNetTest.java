package org.pnx.beacon.proxy.network;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.cloudburstmc.netty.signaling.ProviderClient;
import org.cloudburstmc.netty.signaling.admission.AdmissionPrincipal;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetLocalPlayerAsInitializedPacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pnx.beacon.api.server.ServerTransport;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NetherNetTest {

    private record Reported(String ticket, ProviderClient.GameOutcome outcome, String reason) {
    }

    private static BeaconConfig.NetherNet settings(List<String> advertise, List<String> stun) {
        return new BeaconConfig.NetherNet(true, 19132, 19136, advertise, stun, List.of(), "beacon", 8, 64,
                new BeaconConfig.Tls(null, null, ""), BeaconConfig.SignalingMode.BUILTIN, List.of(),
                new BeaconConfig.Nxs("", "https://agent.warden.cloud", false, true, Map.of(), false));
    }

    @Test
    void advertisesTheBoundAddressOnlyWhenNothingElseSaysWhereTheNetworkIs() {
        assertEquals(List.of("play.example.com"),
                NetherNetListener.advertisedAddresses(settings(List.of("play.example.com"), List.of()), "10.0.0.5"));
        assertEquals(List.of("10.0.0.5"),
                NetherNetListener.advertisedAddresses(settings(List.of(), List.of()), "10.0.0.5"));
        assertEquals(List.of(), NetherNetListener.advertisedAddresses(settings(List.of(), List.of()), "0.0.0.0"),
                "a wildcard bind leaves gathering to the transport");
        assertEquals(List.of(), NetherNetListener.advertisedAddresses(
                settings(List.of(), List.of("stun:stun.example.com:3478")), "10.0.0.5"),
                "the transport takes no address list next to STUN servers");
    }

    @Test
    void reportsAJoinOnceThePlayerSpawnedAndNothingAfter() {
        List<Reported> reported = new ArrayList<>();
        EmbeddedChannel channel = admittedChannel(reported, protocol -> true);

        channel.writeInbound(wrap(new SetLocalPlayerAsInitializedPacket()));
        channel.writeOutbound(disconnect());

        assertEquals(List.of(new Reported("ticket-1", ProviderClient.GameOutcome.JOINED, "play_ready")), reported);
        channel.finishAndReleaseAll();
    }

    @Test
    void reportsAnUnsupportedVersionWhenTheProxyTurnsThePlayerAway() {
        List<Reported> reported = new ArrayList<>();
        EmbeddedChannel channel = admittedChannel(reported, protocol -> protocol != 1);

        RequestNetworkSettingsPacket settings = new RequestNetworkSettingsPacket();
        settings.setClientNetworkVersion(1);
        channel.writeInbound(wrap(settings));
        channel.writeOutbound(disconnect());

        assertEquals(List.of(new Reported("ticket-1", ProviderClient.GameOutcome.REJECTED, "unsupported_version")),
                reported);
        channel.finishAndReleaseAll();
    }

    @Test
    void ignoresConnectionsTheProviderDidNotAdmit() {
        List<Reported> reported = new ArrayList<>();
        AtomicLong dropped = new AtomicLong();
        EmbeddedChannel channel = new EmbeddedChannel(new GameOutcomeObserver(
                (ticket, outcome, reason) -> reported.add(new Reported(ticket, outcome, reason)), p -> true, dropped));

        channel.writeInbound(wrap(new SetLocalPlayerAsInitializedPacket()));

        assertTrue(reported.isEmpty());
        assertEquals(0, dropped.get());
        channel.finishAndReleaseAll();
    }

    @Test
    void keepsTheOperatorLinkInAPrivateFileAndRemovesItWhenGone(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("nethernet").resolve("operator-link.txt");
        String message = NxsProvider.storeOperatorAction(file, Optional.of(new ProviderClient.OperatorAction(
                URI.create("https://provider.example/claim/abc"), "Claim this network.", 0L)));

        assertTrue(message.contains(file.toString()));
        assertFalse(message.contains("/claim/abc"), "the link grants access: it stays out of the log");
        assertTrue(Files.readString(file).contains("https://provider.example/claim/abc"));

        assertNull(NxsProvider.storeOperatorAction(file, Optional.empty()));
        assertFalse(Files.exists(file));
    }

    @Test
    void parsesBackendTransportNames() {
        assertEquals(ServerTransport.NETHERNET, ServerTransport.parse(" NetherNet "));
        assertEquals(ServerTransport.NETHERNET, ServerTransport.parse("webrtc"));
        assertEquals(ServerTransport.RAKNET, ServerTransport.parse("raknet"));
        assertNull(ServerTransport.parse("quic"));
        assertEquals("nethernet", ServerTransport.NETHERNET.configName());
    }

    @Test
    void boundsCountsToWhatTheProviderTakes() {
        assertEquals(0, NxsProvider.bounded(-5));
        assertEquals(1_000_000, NxsProvider.bounded(Integer.MAX_VALUE));
        assertEquals(42, NxsProvider.bounded(42));
    }

    private static EmbeddedChannel admittedChannel(List<Reported> reported,
                                                   java.util.function.IntPredicate supported) {
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.attr(AdmissionPrincipal.KEY).set(new AdmissionPrincipal("ticket-1", "net-1", "00", "key-1"));
        channel.pipeline().addLast(new GameOutcomeObserver(
                (ticket, outcome, reason) -> reported.add(new Reported(ticket, outcome, reason)), supported,
                new AtomicLong()));
        return channel;
    }

    private static BedrockPacketWrapper wrap(org.cloudburstmc.protocol.bedrock.packet.BedrockPacket packet) {
        BedrockPacketWrapper wrapper = BedrockPacketWrapper.create(0, 0, 0, null, Unpooled.EMPTY_BUFFER);
        wrapper.setPacket(packet);
        return wrapper;
    }

    private static BedrockPacketWrapper disconnect() {
        return BedrockPacketWrapper.create(0x05, 0, 0, null, Unpooled.EMPTY_BUFFER);
    }
}
