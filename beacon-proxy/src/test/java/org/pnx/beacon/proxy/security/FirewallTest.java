package org.pnx.beacon.proxy.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.pnx.beacon.proxy.store.SqlDatabase;

import java.net.InetAddress;
import java.nio.file.Files;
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

        firewall.flush();
        Firewall reloaded = new Firewall(file, now::get);
        reloaded.load();
        assertEquals(2, reloaded.bans().size());

        now.addAndGet(Duration.ofMinutes(11).toMillis());
        assertFalse(reloaded.findBan(address).isPresent(), "timed bans end");
        assertTrue(reloaded.findBan("Griefer", null).isPresent(), "permanent bans stay");

        assertTrue(reloaded.unban("GRIEFER"));
        assertFalse(reloaded.unban("GRIEFER"));
        assertTrue(reloaded.bans().isEmpty());
        firewall.close();
        reloaded.close();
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
        firewall.close();
    }

    @Test
    void manyBansStayCheapAndExact(@TempDir Path dir) throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        Firewall firewall = new Firewall(dir.resolve("firewall.json"), now::get);
        for (int i = 0; i < 2_000; i++) {
            InetAddress flooder = InetAddress.getByAddress(new byte[]{10, 1, (byte) (i >> 8), (byte) i});
            firewall.apply(new Firewall.Ban(Firewall.Type.ADDRESS, IpRange.of(flooder).toString(), null, "flood",
                    now.get(), now.get() + 60_000, "Firewall", true));
        }
        firewall.banAddress(IpRange.parse("203.0.113.0/24").orElseThrow(), null, "range", "Admin", false);
        long start = System.nanoTime();
        for (int i = 0; i < 100_000; i++) {
            firewall.findBan(InetAddress.getByAddress(new byte[]{(byte) 198, 51, 100, (byte) i}));
        }
        assertTrue(System.nanoTime() - start < java.util.concurrent.TimeUnit.SECONDS.toNanos(2),
                "the connection check must not scale with the number of bans");
        assertTrue(firewall.findBan(InetAddress.getByName("10.1.3.7")).isPresent(), "single addresses are found");
        assertTrue(firewall.findBan(InetAddress.getByName("203.0.113.99")).isPresent(), "ranges are found");
        assertFalse(firewall.findBan(InetAddress.getByName("10.2.0.1")).isPresent());

        assertTrue(firewall.unban("10.1.3.7"));
        assertFalse(firewall.findBan(InetAddress.getByName("10.1.3.7")).isPresent(), "a lifted ban leaves the index");
        now.addAndGet(61_000);
        assertFalse(firewall.findBan(InetAddress.getByName("10.1.0.1")).isPresent(), "expired bans no longer match");
        assertTrue(firewall.findBan(InetAddress.getByName("203.0.113.1")).isPresent(), "permanent ones still do");
        firewall.close();
    }

    @Test
    void automaticBansAreSavedBehindTheCaller(@TempDir Path dir) throws Exception {
        AtomicLong now = new AtomicLong(5_000_000);
        Path file = dir.resolve("firewall.json");
        Firewall firewall = new Firewall(file, now::get);
        InetAddress address = InetAddress.getByName("192.0.2.77");
        for (int i = 0; i < 3; i++) {
            firewall.recordViolation(address, AUTO_BAN);
        }
        assertTrue(firewall.findBan(address).isPresent(), "enforced at once, before it is written");
        firewall.flush();
        Firewall reloaded = new Firewall(file, now::get);
        reloaded.load();
        assertTrue(reloaded.findBan(address).isPresent(), "written once the writer is done");
        firewall.close();
    }

    @Test
    void allowListForWhitelistMode(@TempDir Path dir) throws Exception {
        Firewall firewall = new Firewall(dir.resolve("firewall.json"));
        IpRange office = IpRange.parse("172.16.0.0/12").orElseThrow();
        assertTrue(firewall.allow(office));
        assertFalse(firewall.allow(office));
        assertTrue(firewall.isAllowed(InetAddress.getByName("172.20.1.1")));
        assertFalse(firewall.isAllowed(InetAddress.getByName("8.8.4.4")));

        firewall.flush();
        Firewall reloaded = new Firewall(dir.resolve("firewall.json"));
        reloaded.load();
        assertEquals(1, reloaded.allowList().size());
        assertTrue(reloaded.disallow(office));
        assertFalse(reloaded.isAllowed(InetAddress.getByName("172.20.1.1")));
        firewall.close();
        reloaded.close();
    }

    @Test
    void withSqlStorageTheDatabaseWinsOverTheFile(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("firewall.json");
        // A file-mode proxy leaves two bans and an allow range in firewall.json...
        Firewall seeded = new Firewall(file);
        seeded.banAddress(IpRange.parse("198.51.100.0/24").orElseThrow(), null, "stale", "Admin", false);
        seeded.banPlayer("OldBot", "2535400000000002", null, "stale", "Admin");
        seeded.allow(IpRange.parse("172.16.0.0/12").orElseThrow());
        seeded.flush();

        // ...then the proxy switches to SQL: the file bans are imported once and become rows.
        SqlDatabase database = SqlDatabase.open(new BeaconConfig.Database("sqlite", "beacon-test.db",
                "", 0, "", "", ""), dir);
        assertTrue(database.enabled());
        Firewall firewall = new Firewall(file, () -> 1_000_000L);
        firewall.attachDatabase(database);
        firewall.load();
        assertEquals(2, firewall.bans().size());
        assertEquals(2, database.read("beacon_bans").size());
        assertEquals(1, firewall.allowList().size(), "the allow list stays in the file");

        // The database is the source of truth: a ban lifted elsewhere (its row deleted, the stale
        // JSON copy left behind) never comes back, and the file stops carrying the bans.
        firewall.unbanQuietly("OldBot");
        firewall.flush();
        assertTrue(database.read("beacon_bans").keySet().stream().noneMatch(id -> id.contains("OldBot")));
        assertFalse(Files.readString(file).contains("OldBot"));

        Firewall staleFile = new Firewall(file);
        staleFile.banPlayer("OldBot", "2535400000000002", null, "resurrection attempt", "Admin");
        staleFile.flush();
        firewall.load();
        assertEquals(1, firewall.bans().size(), "only the banned range, from the database");
        assertTrue(firewall.unban("198.51.100.0/24"));
        assertTrue(firewall.bans().isEmpty());
        firewall.close();
        assertFalse(Files.readString(file).contains("198.51.100.0/24"));
        database.close();
    }

    @Test
    void aFloodOfAutomaticBansStaysCheap(@TempDir Path dir) throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        Firewall firewall = new Firewall(dir.resolve("firewall.json"), now::get);
        firewall.banPlayer("Griefer", "2535", null, "grief", "staff");
        firewall.banAddress(IpRange.parse("10.9.0.0/16").orElseThrow(), null, "range", "staff", false);
        int count = 100_000;
        long start = System.nanoTime();
        for (int i = 0; i < count; i++) {
            byte[] address = {(byte) 100, (byte) (i >> 16), (byte) (i >> 8), (byte) i};
            firewall.banAddress(IpRange.of(InetAddress.getByAddress(address)), Duration.ofSeconds(60), "flood",
                    "Firewall", true);
        }
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis < 5_000, count + " automatic bans took " + millis + " ms");
        assertEquals(count + 2, firewall.size());

        assertTrue(firewall.findBan(InetAddress.getByAddress(new byte[]{100, 0, 1, 2})).isPresent());
        assertTrue(firewall.findBan(InetAddress.getByName("10.9.3.4")).isPresent(), "ranges still apply");
        assertTrue(firewall.findBan("griefer", null).isPresent(), "player bans still apply");
        assertFalse(firewall.findBan(InetAddress.getByName("192.0.2.1")).isPresent());

        // Banning the same address again replaces its ban rather than adding one.
        firewall.banAddress(IpRange.of(InetAddress.getByAddress(new byte[]{100, 0, 1, 2})), null, "again", "staff", false);
        assertEquals(count + 2, firewall.size());
        assertTrue(firewall.findBan(InetAddress.getByAddress(new byte[]{100, 0, 1, 2})).orElseThrow().isPermanent());

        assertTrue(firewall.unban("100.0.1.2"));
        assertFalse(firewall.findBan(InetAddress.getByAddress(new byte[]{100, 0, 1, 2})).isPresent());
        assertTrue(firewall.unban("10.9.0.0/16"));
        assertFalse(firewall.findBan(InetAddress.getByName("10.9.3.4")).isPresent());
        assertTrue(firewall.unban("Griefer"));
        assertFalse(firewall.findBan("griefer", null).isPresent());

        now.addAndGet(61_000);
        firewall.cleanup(AUTO_BAN);
        assertEquals(0, firewall.size(), "expired bans are dropped");
        firewall.close();
    }
}
