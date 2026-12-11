package org.pnx.beacon.proxy.link;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.config.ConfigLoader;

import java.io.StringReader;
import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PairingSelfTest {

    @Test
    void aServerOnBeaconsOwnPortIsBeaconItself() throws Exception {
        BeaconConfig config = ConfigLoader.parse(new StringReader("""
                listener:
                  port: 19132
                servers:
                  lobby:
                    address: "127.0.0.1:19133"
                try: [lobby]
                forwarding:
                  mode: none
                nethernet:
                  enabled: true
                  port: 19140
                """), "config.yml");
        InetAddress loopback = InetAddress.getByName("127.0.0.1");

        assertTrue(PairingManager.pointsAtProxy(loopback, 19132, config), "RakNet listener port");
        assertTrue(PairingManager.pointsAtProxy(loopback, 19140, config), "NetherNet signaling port");
        assertTrue(PairingManager.pointsAtProxy(InetAddress.getByName("0.0.0.0"), 19132, config));
        assertFalse(PairingManager.pointsAtProxy(loopback, 19133, config), "a server's own port");
        assertFalse(PairingManager.pointsAtProxy(InetAddress.getByName("203.0.113.9"), 19132, config),
                "another machine may use 19132");
    }
}
