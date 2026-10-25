package org.pnx.beacon.proxy.security;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.zip.GZIPInputStream;

/**
 * Country or AS number of an address, from the free DB-IP "Lite" CSV databases
 * (https://db-ip.com/db/lite.php, CC BY 4.0): {@code ip-to-country-lite} rows are
 * {@code start,end,country}, {@code ip-to-asn-lite} rows are {@code start,end,asn,organisation}.
 * Plain or gzipped files both work.
 */
public final class GeoIpDatabase {

    /** What a range belongs to: a country code, or an AS number and its owner. */
    public record Entry(String country, long asn, String organisation) {
    }

    private final IpIntervals<Entry> ranges;

    private GeoIpDatabase(IpIntervals<Entry> ranges) {
        this.ranges = ranges;
    }

    public static GeoIpDatabase load(Path file) throws IOException {
        IpIntervals<Entry> ranges = new IpIntervals<>();
        try (InputStream raw = Files.newInputStream(file);
             InputStream in = file.getFileName().toString().endsWith(".gz") ? new GZIPInputStream(raw, 64 * 1024) : raw;
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 64 * 1024)) {
            String line;
            int number = 0;
            while ((line = reader.readLine()) != null) {
                number++;
                String[] fields = line.split(",", 4);
                if (fields.length < 3) {
                    continue;
                }
                try {
                    InetAddress start = literal(fields[0]);
                    InetAddress end = literal(fields[1]);
                    String third = unquote(fields[2]);
                    Entry entry = third.chars().allMatch(Character::isDigit) && !third.isEmpty()
                            ? new Entry(null, Long.parseLong(third), fields.length > 3 ? unquote(fields[3]) : "")
                            : new Entry(third.toUpperCase(java.util.Locale.ROOT), -1, null);
                    ranges.add(start, end, entry);
                } catch (IllegalArgumentException e) {
                    if (number > 1) {
                        // The first line may be a header; a bad line further down is worth knowing about.
                        throw new IOException(file.getFileName() + " line " + number + ": " + e.getMessage(), e);
                    }
                }
            }
        }
        return new GeoIpDatabase(ranges.build(false));
    }

    public Optional<Entry> lookup(InetAddress address) {
        return ranges.find(address);
    }

    public int size() {
        return ranges.size();
    }

    private static InetAddress literal(String text) {
        Optional<IpRange> range = IpRange.parse(unquote(text));
        if (range.isEmpty()) {
            throw new IllegalArgumentException("not an address: " + text);
        }
        try {
            return InetAddress.getByAddress(range.get().network());
        } catch (java.net.UnknownHostException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static String unquote(String text) {
        String trimmed = text.trim();
        return trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")
                ? trimmed.substring(1, trimmed.length() - 1) : trimmed;
    }
}
