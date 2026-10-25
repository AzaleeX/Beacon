package org.pnx.beacon.proxy.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NetworkShieldTest {

    private static InetAddress ip(String text) throws Exception {
        return InetAddress.getByName(text);
    }

    @Test
    void countryAndAsnDatabases(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("country.csv"), """
                1.0.0.0,1.0.0.255,AU
                10.0.0.0,10.255.255.255,FR
                "2001:db8::","2001:db8:ffff:ffff:ffff:ffff:ffff:ffff","DE"
                """);
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(dir.resolve("asn.csv.gz")))) {
            out.write("""
                    10.0.0.0,10.0.255.255,16276,"OVH SAS"
                    10.1.0.0,10.1.255.255,13335,"Cloudflare, Inc."
                    """.getBytes(StandardCharsets.UTF_8));
        }
        GeoIpDatabase countries = GeoIpDatabase.load(dir.resolve("country.csv"));
        assertEquals("FR", countries.lookup(ip("10.20.30.40")).orElseThrow().country());
        assertEquals("AU", countries.lookup(ip("1.0.0.0")).orElseThrow().country());
        assertEquals("AU", countries.lookup(ip("1.0.0.255")).orElseThrow().country());
        assertTrue(countries.lookup(ip("1.0.1.0")).isEmpty());
        assertTrue(countries.lookup(ip("9.255.255.255")).isEmpty());
        assertEquals("DE", countries.lookup(ip("2001:db8::42")).orElseThrow().country());
        assertTrue(countries.lookup(ip("2001:db9::1")).isEmpty());

        GeoIpDatabase asns = GeoIpDatabase.load(dir.resolve("asn.csv.gz"));
        GeoIpDatabase.Entry cloudflare = asns.lookup(ip("10.1.2.3")).orElseThrow();
        assertEquals(13335, cloudflare.asn());
        assertEquals("Cloudflare, Inc.", cloudflare.organisation());

        NetworkShield shield = new NetworkShield(dir);
        BeaconConfig.Shield rules = new BeaconConfig.Shield("country.csv", "asn.csv.gz", List.of(), List.of("FR"),
                List.of(13335L), List.of(), 12, false, 30, 5);
        shield.load(rules, Runnable::run);
        assertEquals("geo-blocked", shield.geoRefusal(ip("10.0.0.1"), rules).orElseThrow());
        assertTrue(shield.geoRefusal(ip("1.0.0.1"), rules).isEmpty());
        BeaconConfig.Shield onlyAustralia = new BeaconConfig.Shield("country.csv", "asn.csv.gz", List.of("au"), List.of(),
                List.of(13335L), List.of(), 12, false, 30, 5);
        assertTrue(shield.geoRefusal(ip("1.0.0.1"), onlyAustralia).isEmpty());
        assertEquals("geo-blocked", shield.geoRefusal(ip("2001:db8::1"), onlyAustralia).orElseThrow());
        assertTrue(shield.describe(ip("10.1.2.3")).contains("AS13335"));
    }

    @Test
    void blocklistsMergeOverlappingRanges(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("list.netset"), """
                # FireHOL style
                203.0.113.0/24
                203.0.113.128/25 ; inside the first one
                198.51.100.7
                2001:db8:bad::/48
                not-an-address
                """);
        Blocklists blocklists = new Blocklists(dir.resolve("cache"));
        blocklists.refresh(List.of(dir.resolve("list.netset").toString(), dir.resolve("missing.txt").toString()));
        assertEquals(3, blocklists.size(), "the /25 is merged into the /24");
        assertTrue(blocklists.find(ip("203.0.113.200")).isPresent());
        assertTrue(blocklists.find(ip("203.0.113.5")).isPresent());
        assertTrue(blocklists.find(ip("198.51.100.7")).isPresent());
        assertFalse(blocklists.find(ip("198.51.100.8")).isPresent());
        assertTrue(blocklists.find(ip("2001:db8:bad:1::1")).isPresent());
    }

    @Test
    void attackModeStartsOnAFloodAndEnds() {
        AtomicLong now = new AtomicLong(100_000);
        AntiBot antiBot = new AntiBot(now::get);
        for (int i = 0; i < 5; i++) {
            antiBot.onConnection(5, 1);
        }
        assertFalse(antiBot.isUnderAttack(), "5 in a second is allowed");
        antiBot.onConnection(5, 1);
        assertTrue(antiBot.isUnderAttack());
        now.addAndGet(61_000);
        assertFalse(antiBot.isUnderAttack(), "attack mode ends by itself");
        antiBot.setForced(true);
        assertTrue(antiBot.isUnderAttack());
        antiBot.setForced(false);
        assertFalse(antiBot.isUnderAttack());
    }
}
