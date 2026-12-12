package org.pnx.beacon.proxy.server;

import org.cloudburstmc.netty.channel.nethernet.signaling.HttpSignalingSettings;
import org.cloudburstmc.netty.channel.nethernet.signaling.NetherNetHTTPClientSignaling;
import org.cloudburstmc.netty.channel.nethernet.signaling.PongData;
import org.pnx.beacon.api.server.ServerInfo;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.api.server.ServerTransport;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.PortUnreachableException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Pings servers with a RakNet unconnected ping, the same request the game's server list sends. Cheap for
 * the backend: no session is created.
 */
public final class ServerPinger {

    private static final byte UNCONNECTED_PING = 0x01;
    private static final byte UNCONNECTED_PONG = 0x1C;
    private static final byte[] MAGIC = {
            0x00, (byte) 0xff, (byte) 0xff, 0x00, (byte) 0xfe, (byte) 0xfe, (byte) 0xfe, (byte) 0xfe,
            (byte) 0xfd, (byte) 0xfd, (byte) 0xfd, (byte) 0xfd, 0x12, 0x34, 0x56, 0x78
    };

    private final ExecutorService executor;
    private final long guid = ThreadLocalRandom.current().nextLong();

    /** @param executor runs the blocking socket calls; virtual threads are ideal */
    public ServerPinger(ExecutorService executor) {
        this.executor = executor;
    }

    /**
     * Pings {@code server} the way it is reached: a RakNet ping, or for a NetherNet server a probe of its
     * HTTP signaling endpoint. Completes with ONLINE or OFFLINE status; never completes exceptionally.
     */
    public CompletableFuture<ServerStatus> ping(ServerInfo server, Duration timeout) {
        if (server.transport() == ServerTransport.NETHERNET) {
            return probeNetherNet(server.address(), timeout);
        }
        return ping(server.address(), timeout);
    }

    /**
     * Asks the server's signaling endpoint (HTTPS first, then HTTP) whether it serves NetherNet. Vanilla
     * BDS answers without a status, so player counts stay unknown there.
     */
    CompletableFuture<ServerStatus> probeNetherNet(InetSocketAddress address, Duration timeout) {
        InetSocketAddress target = address.isUnresolved()
                ? new InetSocketAddress(address.getHostString(), address.getPort())
                : address;
        if (target.isUnresolved()) {
            return CompletableFuture.completedFuture(offline());
        }
        long sentAt = System.currentTimeMillis();
        try {
            return NetherNetHTTPClientSignaling.probe(target, HttpSignalingSettings.DEFAULT)
                    .orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                    .thenApply(probe -> online(probe.motd(), sentAt))
                    .exceptionally(t -> offline());
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(offline());
        }
    }

    static ServerStatus online(PongData motd, long sentAt) {
        long now = System.currentTimeMillis();
        long latency = Math.max(0, now - sentAt);
        if (motd == null) {
            return new ServerStatus(ServerStatus.State.ONLINE, latency, -1, -1, "", now);
        }
        return new ServerStatus(ServerStatus.State.ONLINE, latency, motd.playerCount(), motd.maxPlayerCount(),
                motd.serverName() == null ? "" : motd.serverName(), now);
    }

    /** RakNet ping. Completes with ONLINE or OFFLINE status; never completes exceptionally. */
    public CompletableFuture<ServerStatus> ping(InetSocketAddress address, Duration timeout) {
        return CompletableFuture.supplyAsync(() -> pingBlocking(address, timeout), executor)
                .exceptionally(t -> offline());
    }

    ServerStatus pingBlocking(InetSocketAddress address, Duration timeout) {
        InetSocketAddress target = address.isUnresolved()
                ? new InetSocketAddress(address.getHostString(), address.getPort())
                : address;
        if (target.isUnresolved()) {
            return offline();
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        try (DatagramSocket socket = new DatagramSocket()) {
            // Connected: only the server's answers are read, and a closed port reports at once (ICMP port
            // unreachable) instead of after the whole timeout, so a dead local server is seen right away.
            socket.connect(target);
            long sentAt = System.currentTimeMillis();
            ByteBuffer request = ByteBuffer.allocate(1 + 8 + MAGIC.length + 8);
            request.put(UNCONNECTED_PING).putLong(sentAt).put(MAGIC).putLong(guid);
            socket.send(new DatagramPacket(request.array(), request.capacity()));

            byte[] buffer = new byte[2048];
            while (true) {
                long remainingMillis = (deadline - System.nanoTime()) / 1_000_000;
                if (remainingMillis <= 0) {
                    return offline();
                }
                socket.setSoTimeout((int) remainingMillis);
                DatagramPacket response = new DatagramPacket(buffer, buffer.length);
                socket.receive(response);
                ServerStatus status = parsePong(response.getData(), response.getLength(), sentAt);
                if (status != null) {
                    return status;
                }
            }
        } catch (SocketTimeoutException | PortUnreachableException e) {
            return offline();
        } catch (IOException e) {
            return offline();
        }
    }

    /** Returns null when the datagram is not a pong to our ping. */
    static ServerStatus parsePong(byte[] data, int length, long sentAt) {
        ByteBuffer buf = ByteBuffer.wrap(data, 0, length);
        if (length < 1 + 8 + 8 + MAGIC.length + 2 || buf.get() != UNCONNECTED_PONG) {
            return null;
        }
        long echoedTime = buf.getLong();
        buf.getLong(); // server guid
        byte[] magic = new byte[MAGIC.length];
        buf.get(magic);
        if (!Arrays.equals(magic, MAGIC) || echoedTime != sentAt) {
            return null;
        }
        int stringLength = buf.getShort() & 0xffff;
        if (stringLength > buf.remaining()) {
            return null;
        }
        String advertisement = new String(data, buf.position(), stringLength, StandardCharsets.UTF_8);
        String[] fields = advertisement.split(";");
        long now = System.currentTimeMillis();
        return new ServerStatus(ServerStatus.State.ONLINE, Math.max(0, now - sentAt),
                fields.length > 4 ? parseInt(fields[4]) : -1,
                fields.length > 5 ? parseInt(fields[5]) : -1,
                fields.length > 1 ? fields[1] : "",
                now);
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static ServerStatus offline() {
        return new ServerStatus(ServerStatus.State.OFFLINE, -1, -1, -1, "", System.currentTimeMillis());
    }
}
