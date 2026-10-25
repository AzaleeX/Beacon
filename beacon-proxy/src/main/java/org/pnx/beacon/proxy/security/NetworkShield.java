package org.pnx.beacon.proxy.security;

import org.pnx.beacon.proxy.config.BeaconConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Executor;

/**
 * The firewall's network-level rules: countries and AS numbers (GeoIP), reputation blocklists, and the
 * anti-bot attack mode. Databases load in the background; until they are ready their rules let everyone in.
 */
public final class NetworkShield {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    private final Path directory;
    private final Blocklists blocklists;
    private final AntiBot antiBot = new AntiBot();
    private volatile GeoIpDatabase countries;
    private volatile GeoIpDatabase asns;

    public NetworkShield(Path directory) {
        this.directory = directory;
        this.blocklists = new Blocklists(directory.resolve("firewall-cache"));
    }

    /** Loads the configured databases and lists in the background. */
    public void load(BeaconConfig.Shield settings, Executor executor) {
        executor.execute(() -> {
            countries = loadDatabase(settings.countryDatabase(), "country");
            asns = loadDatabase(settings.asnDatabase(), "ASN");
        });
        refreshBlocklists(settings, executor);
    }

    public void refreshBlocklists(BeaconConfig.Shield settings, Executor executor) {
        if (!settings.blocklists().isEmpty()) {
            executor.execute(() -> blocklists.refresh(settings.blocklists()));
        }
    }

    private GeoIpDatabase loadDatabase(String file, String kind) {
        if (file.isBlank()) {
            return null;
        }
        Path path = directory.resolve(file);
        long started = System.currentTimeMillis();
        try {
            GeoIpDatabase database = GeoIpDatabase.load(path);
            LOGGER.info("Loaded the {} database {} ({} ranges in {} ms)", kind, path.getFileName(), database.size(),
                    System.currentTimeMillis() - started);
            return database;
        } catch (IOException e) {
            LOGGER.error("Cannot load the {} database {}: {}. Its rules are off.", kind, path, e.getMessage());
            return null;
        }
    }

    /** Counts a connection for the anti-bot. Returns the source of a blocklist listing the address. */
    public Optional<String> onConnection(InetAddress address, BeaconConfig.Shield settings) {
        if (settings.antiBot()) {
            antiBot.onConnection(settings.connectionsPerSecond(), settings.attackMinutes());
        }
        return blocklists.find(address);
    }

    /** The message key for an address the country/ASN rules keep out, empty when it may join. */
    public Optional<String> geoRefusal(InetAddress address, BeaconConfig.Shield settings) {
        GeoIpDatabase countryDatabase = countries;
        if (countryDatabase != null && (!settings.allowCountries().isEmpty() || !settings.denyCountries().isEmpty())) {
            Optional<String> country = countryDatabase.lookup(address).map(GeoIpDatabase.Entry::country);
            if (country.isPresent()) {
                String code = country.get().toUpperCase(Locale.ROOT);
                boolean allowed = settings.allowCountries().isEmpty()
                        || settings.allowCountries().stream().anyMatch(code::equalsIgnoreCase);
                if (!allowed || settings.denyCountries().stream().anyMatch(code::equalsIgnoreCase)) {
                    return Optional.of("geo-blocked");
                }
            }
        }
        GeoIpDatabase asnDatabase = asns;
        if (asnDatabase != null && !settings.denyAsns().isEmpty()) {
            Optional<Long> asn = asnDatabase.lookup(address).map(GeoIpDatabase.Entry::asn);
            if (asn.isPresent() && settings.denyAsns().contains(asn.get())) {
                return Optional.of("asn-blocked");
            }
        }
        return Optional.empty();
    }

    /** What the databases know about an address, for /firewall geo. */
    public String describe(InetAddress address) {
        GeoIpDatabase countryDatabase = countries;
        GeoIpDatabase asnDatabase = asns;
        String country = countryDatabase == null ? "no database"
                : countryDatabase.lookup(address).map(GeoIpDatabase.Entry::country).orElse("unknown");
        String asn = asnDatabase == null ? "no database"
                : asnDatabase.lookup(address).map(entry -> "AS" + entry.asn() + " " + entry.organisation()).orElse("unknown");
        String listed = blocklists.find(address).map(source -> "listed by " + source).orElse("not listed");
        return "country " + country + ", " + asn + ", " + listed;
    }

    public AntiBot antiBot() {
        return antiBot;
    }

    public int blocklistSize() {
        return blocklists.size();
    }

    public boolean hasCountries() {
        return countries != null;
    }

    public boolean hasAsns() {
        return asns != null;
    }
}
