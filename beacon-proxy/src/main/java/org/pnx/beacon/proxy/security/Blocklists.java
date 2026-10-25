package org.pnx.beacon.proxy.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Reputation lists: addresses and ranges known for abuse (FireHOL level 1, Spamhaus DROP, your own
 * file...), one per line, {@code #} or {@code ;} starting a comment. Sources are local files or https
 * URLs; downloads are cached on disk, so a list that cannot be fetched keeps its last copy.
 */
public final class Blocklists {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    private final Path cache;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private volatile IpIntervals<String> listed = new IpIntervals<String>().build(true);

    public Blocklists(Path cache) {
        this.cache = cache;
    }

    /** Loads (and downloads) every source; blocks, so call it off the network threads. */
    public void refresh(List<String> sources) {
        IpIntervals<String> fresh = new IpIntervals<>();
        int total = 0;
        for (String source : sources) {
            Optional<String> text = read(source);
            if (text.isEmpty()) {
                continue;
            }
            int count = 0;
            for (String line : text.get().split("\r?\n")) {
                String entry = line.split("[#;]", 2)[0].trim().split("\\s+", 2)[0];
                Optional<IpRange> range = IpRange.parse(entry);
                if (range.isPresent()) {
                    fresh.add(range.get(), source);
                    count++;
                }
            }
            total += count;
            LOGGER.info("Blocklist {}: {} range(s)", source, count);
        }
        listed = fresh.build(true);
        if (!sources.isEmpty()) {
            LOGGER.info("Blocklists loaded: {} range(s) from {} source(s)", total, sources.size());
        }
    }

    /** The source listing {@code address}, if any. */
    public Optional<String> find(InetAddress address) {
        return listed.find(address);
    }

    public int size() {
        return listed.size();
    }

    private Optional<String> read(String source) {
        try {
            if (!source.startsWith("http://") && !source.startsWith("https://")) {
                return Optional.of(Files.readString(Path.of(source), StandardCharsets.UTF_8));
            }
            Path cached = cache.resolve(hash(source) + ".txt");
            try {
                HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(source))
                        .timeout(Duration.ofSeconds(30)).header("User-Agent", "Beacon-Proxy").build(),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) {
                    throw new IOException("HTTP " + response.statusCode());
                }
                Files.createDirectories(cache);
                Files.writeString(cached, response.body(), StandardCharsets.UTF_8);
                return Optional.of(response.body());
            } catch (IOException e) {
                if (Files.exists(cached)) {
                    LOGGER.warn("Cannot download {} ({}); using the last copy", source, e.getMessage());
                    return Optional.of(Files.readString(cached, StandardCharsets.UTF_8));
                }
                throw e;
            }
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.error("Cannot read blocklist {}: {}", source, e.getMessage());
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
