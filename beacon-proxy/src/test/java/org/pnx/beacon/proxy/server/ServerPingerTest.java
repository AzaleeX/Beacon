package org.pnx.beacon.proxy.server;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.server.ServerStatus;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerPingerTest {

    private static final byte[] MAGIC = {
            0x00, (byte) 0xff, (byte) 0xff, 0x00, (byte) 0xfe, (byte) 0xfe, (byte) 0xfe, (byte) 0xfe,
            (byte) 0xfd, (byte) 0xfd, (byte) 0xfd, (byte) 0xfd, 0x12, 0x34, 0x56, 0x78
    };

    @Test
    void readsTheAdvertisementOfAnAnsweringServer() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            Thread responder = Thread.ofVirtual().start(() -> {
                try {
                    byte[] buffer = new byte[64];
                    DatagramPacket request = new DatagramPacket(buffer, buffer.length);
                    server.receive(request);
                    long time = ByteBuffer.wrap(buffer, 1, 8).getLong();
                    byte[] motd = "MCPE;Lobby;2193;1.26.50;12;100;1;Beacon;Survival;1;19133;19133;"
                            .getBytes(StandardCharsets.UTF_8);
                    ByteBuffer pong = ByteBuffer.allocate(1 + 8 + 8 + 16 + 2 + motd.length);
                    pong.put((byte) 0x1C).putLong(time).putLong(42).put(MAGIC).putShort((short) motd.length).put(motd);
                    server.send(new DatagramPacket(pong.array(), pong.capacity(), request.getSocketAddress()));
                } catch (Exception ignored) {
                }
            });
            ServerPinger pinger = new ServerPinger(Executors.newVirtualThreadPerTaskExecutor());
            ServerStatus status = pinger.ping(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()),
                    Duration.ofSeconds(2)).get(5, TimeUnit.SECONDS);
            responder.join();
            assertEquals(ServerStatus.State.ONLINE, status.state());
            assertEquals(12, status.onlinePlayers());
            assertEquals(100, status.maxPlayers());
            assertEquals("Lobby", status.motd());
        }
    }

    @Test
    void silentServersAreOffline() throws Exception {
        int port;
        try (DatagramSocket probe = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        long start = System.nanoTime();
        ServerStatus status = new ServerPinger(Executors.newVirtualThreadPerTaskExecutor())
                .ping(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), Duration.ofMillis(300))
                .get(5, TimeUnit.SECONDS);
        assertEquals(ServerStatus.State.OFFLINE, status.state());
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3));
    }

    @Test
    void aClosedPortIsOfflineWithoutWaitingForTheTimeout() throws Exception {
        int port;
        try (DatagramSocket probe = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        long start = System.nanoTime();
        ServerStatus status = new ServerPinger(Executors.newVirtualThreadPerTaskExecutor())
                .ping(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), Duration.ofSeconds(10))
                .get(15, TimeUnit.SECONDS);
        assertEquals(ServerStatus.State.OFFLINE, status.state());
        // Nobody listens: the loopback answers "port unreachable" and the ping gives up at once.
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5),
                "took " + (System.nanoTime() - start) / 1_000_000 + " ms");
    }

    @Test
    void ignoresDatagramsThatAreNotOurPong() {
        byte[] garbage = new byte[40];
        Arrays.fill(garbage, (byte) 1);
        assertEquals(null, ServerPinger.parsePong(garbage, garbage.length, 0));
    }
}
