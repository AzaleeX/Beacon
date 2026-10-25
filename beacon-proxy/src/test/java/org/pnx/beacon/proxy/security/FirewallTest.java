package org.pnx.beacon.proxy.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FirewallTest {

    private static final BeaconConfig.Firewall AUTO_BAN = new BeaconConfig.Firewall(true, 3, 60, 600, false);

    @Test
    void rangesMatchAddressesAndNeverResolveNames() throws Exception {
        IpRange range = IpRange.parse("10.1.0.0/16").orElseThrow();
        assertTrue(range.contains(InetAddress.getByName("10.1.200.3")));
        assertFalse(range.contains(InetAddress.getByName("10.2.0.1")));
        assertFalse(range.contains(InetAddress.getByName("::1")), "IPv4 ranges never match IPv6");
        assertEquals("10.1.0.0/16", IpRange.parse("10.1.77.9/16").orElseThrow().toString(), "host bits are dropped");

        assertTrue(IpRange.parse("2001:db8::/32").orElseThrow().contains(InetAddress.getByName("2001:db8:1::5")));
        assertEquals("203.0.113.7", IpRange.parse("203.0.113.7").orElseThrow().toString());
        assertTrue(IpRange.parse("0.0.0.0/0").orElseThrow().contains(InetAddress.getByName("8.8.8.8")));

        assertTrue(IpRange.parse("example.com").isEmpty(), "names are not addresses");
        assertTrue(IpRange.parse("Steve").isEmpty());
        assertTrue(IpRange.parse("10.0.0.0/33").isEmpty());
        assertTrue(IpRange.parse("10.0.0.0/x").isEmpty());
    }

    @Test
    void bansExpireAndSurviveARestart(@TempDir Path dir) throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        Path file = dir.resolve("firewall.json");
        Firewall firewall = new Firewall(file, now::get);
        InetAddress address = InetAddress.getByName("198.51.100.20");

        firewall.banAddress(IpRange.parse("198.51.100.0/24").orElseThrow(), Duration.ofMinutes(10), "spam", "Admin", false);
        firewall.banPlayer("Griefer", "2535400000000001", null, "griefing", "Admin");
        assertTrue(firewall.findBan(address).isPresent());
        assertTrue(firewall.findBan("griefer", null).isPresent(), "names match whatever their case");
        assertTrue(firewall.findBan("NewName", "2535400000000001").isPresent(), "the XUID follows a renamed player");
        assertFalse(firewall.findBan("Someone", "2535400000000002").isPresent());

        Firewall reloaded = new Firewall(file, now::get);
        reloaded.load();
        assertEquals(2, reloaded.bans().size());

        now.addAndGet(Duration.ofMinutes(11).toMillis());
        assertFalse(reloaded.findBan(address).isPresent(), "timed bans end");
        assertTrue(reloaded.findBan("Griefer", null).isPresent(), "permanent bans stay");

        assertTrue(reloaded.unban("GRIEFER"));
        assertFalse(reloaded.unban("GRIEFER"));
        assertTrue(reloaded.bans().isEmpty());
    }

    @Test
    void floodingAddressesAreBannedAutomatically(@TempDir Path dir) throws Exception {
        AtomicLong now = new AtomicLong(5_000_000);
        Firewall firewall = new Firewall(dir.resolve("firewall.json"), now::get);
        InetAddress address = InetAddress.getByName("192.0.2.50");

        assertTrue(firewall.recordViolation(address, AUTO_BAN).isEmpty());
        now.addAndGet(61_000);
        // The first hit is out of the window: two more are not enough.
        assertTrue(firewall.recordViolation(address, AUTO_BAN).isEmpty());
        assertTrue(firewall.recordViolation(address, AUTO_BAN).isEmpty());
        Firewall.Ban ban = firewall.recordViolation(address, AUTO_BAN).orElseThrow();
        assertTrue(ban.automatic());
        assertTrue(firewall.findBan(address).isPresent());

        InetAddress loopback = InetAddress.getLoopbackAddress();
        for (int i = 0; i < 10; i++) {
            assertTrue(firewall.recordViolation(loopback, AUTO_BAN).isEmpty(), "loopback is never banned automatically");
        }
        assertTrue(firewall.recordViolation(address, new BeaconConfig.Firewall(false, 1, 60, 600, false)).isEmpty());
    }

    @Test
    void allowListForWhitelistMode(@TempDir Path dir) throws Exception {
        Firewall firewall = new Firewall(dir.resolve("firewall.json"));
        IpRange office = IpRange.parse("172.16.0.0/12").orElseThrow();
        assertTrue(firewall.allow(office));
        assertFalse(firewall.allow(office));
        assertTrue(firewall.isAllowed(InetAddress.getByName("172.20.1.1")));
        assertFalse(firewall.isAllowed(InetAddress.getByName("8.8.4.4")));

        Firewall reloaded = new Firewall(dir.resolve("firewall.json"));
        reloaded.load();
        assertEquals(1, reloaded.allowList().size());
        assertTrue(reloaded.disallow(office));
        assertFalse(reloaded.isAllowed(InetAddress.getByName("172.20.1.1")));
    }
}
