package org.pnx.beacon.api.server;

import java.net.InetSocketAddress;
import java.util.Objects;

/**
 * Static description of a backend server.
 *
 * @param name       unique name, e.g. {@code lobby}
 * @param address    where the server listens
 * @param restricted when true, players need {@code beacon.server.<name>} to join it
 */
public record ServerInfo(String name, InetSocketAddress address, boolean restricted) {

    public ServerInfo {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(address, "address");
        if (name.isBlank()) {
            throw new IllegalArgumentException("server name cannot be blank");
        }
    }

    public ServerInfo(String name, InetSocketAddress address) {
        this(name, address, false);
    }
}
