package org.pnx.beacon.proxy.server;

import org.pnx.beacon.api.player.Player;
import org.pnx.beacon.api.server.BackendServer;
import org.pnx.beacon.api.server.ServerHealth;
import org.pnx.beacon.api.server.ServerInfo;
import org.pnx.beacon.api.server.ServerStatus;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class BackendServerImpl implements BackendServer {

    private volatile ServerInfo info;
    private volatile ServerStatus status = ServerStatus.UNKNOWN;
    private volatile ServerHealth health;
    private volatile Boolean chunkMode;
    private volatile String software;
    private final Set<Player> players = ConcurrentHashMap.newKeySet();

    public BackendServerImpl(ServerInfo info) {
        this.info = Objects.requireNonNull(info, "info");
    }

    @Override
    public ServerInfo getInfo() {
        return info;
    }

    /** Applies a reloaded address or restriction; the name never changes. */
    void updateInfo(ServerInfo info) {
        if (!info.name().equals(this.info.name())) {
            throw new IllegalArgumentException("server name cannot change");
        }
        this.info = info;
    }

    @Override
    public Collection<Player> getPlayers() {
        return Collections.unmodifiableSet(players);
    }

    public void addPlayer(Player player) {
        players.add(player);
    }

    public void removePlayer(Player player) {
        players.remove(player);
    }

    @Override
    public ServerStatus getStatus() {
        return status;
    }

    public void setStatus(ServerStatus status) {
        this.status = Objects.requireNonNull(status);
    }

    /** Pings in a row an online server did not answer; one lost datagram must not take it out of routing. */
    private final java.util.concurrent.atomic.AtomicInteger missedPings = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Applies a health check result. An online server is only marked offline after {@code confirm} misses in
     * a row (a single UDP ping can be lost); returns whether the status was applied.
     */
    public boolean applyCheck(ServerStatus checked, int confirm) {
        if (checked.state() == ServerStatus.State.OFFLINE && status.state() == ServerStatus.State.ONLINE
                && missedPings.incrementAndGet() < confirm) {
            return false;
        }
        if (checked.state() != ServerStatus.State.OFFLINE) {
            missedPings.set(0);
        }
        setStatus(checked);
        return true;
    }

    @Override
    public Optional<ServerHealth> getHealth() {
        return Optional.ofNullable(health);
    }

    /** Latest report of the server's Beacon-PNX plugin; null when it is no longer linked. */
    public void setHealth(ServerHealth health) {
        this.health = health;
    }

    /**
     * Whether the server sends its chunks in sub-chunk request mode, as last seen in one of its chunks; null
     * until then. Servers of different PowerNukkitX versions may differ, which rules out a fast switch.
     */
    public Boolean chunkMode() {
        return chunkMode;
    }

    public void setChunkMode(boolean subChunkRequests) {
        this.chunkMode = subChunkRequests;
    }

    /** Name, version and build of the server software, as its Beacon-PNX plugin reported; null until linked. */
    public String software() {
        return software;
    }

    public void setSoftware(String software) {
        this.software = software == null || software.isBlank() ? null : software;
    }

    @Override
    public String toString() {
        return info.name();
    }
}
