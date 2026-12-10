package org.pnx.beacon.api.server;

import java.net.InetSocketAddress;
import java.util.Objects;

/**
 * Static description of a backend server.
 *
 * @param name       unique name, e.g. {@code lobby}
 * @param address    where the server listens
 * @param restricted when true, players need {@code beacon.server.<name>} to join it
 * @param transport  how the proxy connects to it, RakNet unless the server is configured otherwise
 */
public record ServerInfo(String name, InetSocketAddress address, boolean restricted, ServerTransport transport) {

    public ServerInfo {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(transport, "transport");
        if (name.isBlank()) {
            throw new IllegalArgumentException("server name cannot be blank");
        }
    }

    public ServerInfo(String name, InetSocketAddress address, boolean restricted) {
        this(name, address, restricted, ServerTransport.RAKNET);
    }

    public ServerInfo(String name, InetSocketAddress address) {
        this(name, address, false, ServerTransport.RAKNET);
    }
}
