package org.pnx.beacon.proxy.config;

import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.pnx.beacon.api.server.ServerTransport;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Reads {@code config.yml}, writing the commented default on first start.
 * <p>
 * Every problem in the file is collected and reported at once, with its path, so an admin fixes a broken
 * config in one go instead of one error per restart.
 */
public final class ConfigLoader {

    private static final String DEFAULT_RESOURCE = "/config.yml";
    private static final String SECRET_PLACEHOLDER = "{{SECRET}}";
    static final String API_TOKEN_PLACEHOLDER = "{{API_TOKEN}}";
    static final String CLUSTER_SECRET_PLACEHOLDER = "{{CLUSTER_SECRET}}";
    private static final Map<String, String> DEFAULT_LEVELS = defaultLevels();
    private static final int DEFAULT_BEDROCK_PORT = 19132;

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    private final List<String> errors = new ArrayList<>();
    /** Per section path: the keys the file has, and the keys Beacon asked for (read or iterated). */
    private final Map<String, Set<String>> presentKeys = new TreeMap<>();
    private final Map<String, Set<String>> requestedKeys = new TreeMap<>();

    private ConfigLoader() {
    }

    /**
     * Loads the config at {@code file}, creating it from the bundled default (with a freshly generated
     * forwarding secret) when it does not exist.
     */
    public static BeaconConfig load(Path file) throws ConfigException {
        try {
            if (Files.notExists(file)) {
                writeDefault(file);
            } else {
                ConfigMigrator.addMissingSections(file, defaultTemplate());
            }
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                return parse(reader, file.getFileName().toString());
            }
        } catch (IOException e) {
            throw new ConfigException("Cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    public static BeaconConfig parse(Reader reader, String sourceName) throws ConfigException {
        return parse(reader, sourceName, warning -> LOGGER.warn("{}: {}", sourceName, warning));
    }

    /**
     * Parses a config, reporting keys Beacon does not know (usually typos, which would otherwise be ignored
     * silently and leave the default in place) to {@code warnings}.
     */
    static BeaconConfig parse(Reader reader, String sourceName, Consumer<String> warnings) throws ConfigException {
        Map<String, Object> root;
        try {
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
            root = loaded == null ? Map.of() : asMap(loaded);
        } catch (YAMLException | ClassCastException e) {
            throw new ConfigException(sourceName + " is not valid YAML: " + e.getMessage(), e);
        }
        ConfigLoader loader = new ConfigLoader();
        BeaconConfig config = loader.read(loader.new Section("", root), defaultMessages());
        if (!loader.errors.isEmpty()) {
            throw new ConfigException(sourceName + " has " + loader.errors.size() + " problem(s):\n  - "
                    + String.join("\n  - ", loader.errors));
        }
        loader.unknownKeys().forEach(warnings);
        return config;
    }

    /** One message per key present in the file that nothing read, with the closest known key when there is one. */
    private List<String> unknownKeys() {
        List<String> unknown = new ArrayList<>();
        presentKeys.forEach((path, present) -> {
            Set<String> requested = requestedKeys.getOrDefault(path, Set.of());
            for (String key : present) {
                if (requested.contains(key)) {
                    continue;
                }
                String full = path.isEmpty() ? key : path + "." + key;
                String suggestion = closest(key, requested, present);
                unknown.add("unknown setting '" + full + "' is ignored"
                        + (suggestion == null ? "" : ", did you mean '" + suggestion + "'?"));
            }
        });
        return unknown;
    }

    /** The requested key, absent from the file, nearest to {@code key}, or null when none is close. */
    static String closest(String key, Set<String> candidates, Set<String> present) {
        String best = null;
        int bestDistance = Math.max(2, key.length() / 3) + 1;
        for (String candidate : candidates) {
            if (present.contains(candidate)) {
                continue;
            }
            int distance = distance(key.toLowerCase(Locale.ROOT), candidate.toLowerCase(Locale.ROOT));
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    /** Levenshtein distance, also counting "_" and "-" as the same character. */
    private static int distance(String a, String b) {
        a = a.replace('_', '-');
        b = b.replace('_', '-');
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    private static Map<String, String> defaultLevels() {
        Map<String, String> levels = new LinkedHashMap<>();
        for (String level : List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL")) {
            levels.put(level, level);
        }
        return Collections.unmodifiableMap(levels);
    }

    /** A random URL-safe secret, for the forwarding secret and the API token. */
    static String randomSecret() {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    /** Fills the placeholders of the bundled template with fresh secrets. */
    static String withSecrets(String template) {
        return template.replace(SECRET_PLACEHOLDER, randomSecret()).replace(API_TOKEN_PLACEHOLDER, randomSecret())
                .replace(CLUSTER_SECRET_PLACEHOLDER, randomSecret());
    }

    private static void writeDefault(Path file) throws IOException {
        String template = withSecrets(defaultTemplate());
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, template, StandardCharsets.UTF_8);
    }

    static String defaultTemplate() throws IOException {
        try (InputStream in = ConfigLoader.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                throw new IOException("bundled " + DEFAULT_RESOURCE + " is missing");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Messages of the bundled config, so a key missing from an older config still has a text. */
    private static Map<String, String> defaultMessages() throws ConfigException {
        try {
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(defaultTemplate());
            Map<String, String> messages = new LinkedHashMap<>();
            asMap(asMap(loaded).get("messages")).forEach((k, v) -> messages.put(k, String.valueOf(v)));
            return messages;
        } catch (IOException e) {
            throw new ConfigException("Cannot read the bundled default config", e);
        }
    }

    private BeaconConfig read(Section root, Map<String, String> defaultMessages) {
        root.string("config-version", ""); // Read by ConfigMigrator.
        Section listenerSection = root.section("listener");
        BeaconConfig.Listener listener = new BeaconConfig.Listener(
                listenerSection.string("host", "0.0.0.0"),
                listenerSection.integer("port", DEFAULT_BEDROCK_PORT, 1, 65535),
                listenerSection.string("motd", "Beacon"),
                listenerSection.string("sub-motd", "Beacon"),
                listenerSection.integer("max-players", 500, 1, 1_000_000));

        PacketCompressionAlgorithm compression = switch (root.string("compression", "zlib").toLowerCase(Locale.ROOT)) {
            case "zlib" -> PacketCompressionAlgorithm.ZLIB;
            case "snappy" -> PacketCompressionAlgorithm.SNAPPY;
            default -> {
                error("compression", "must be zlib or snappy");
                yield PacketCompressionAlgorithm.ZLIB;
            }
        };

        Map<String, BeaconConfig.ServerEntry> servers = new LinkedHashMap<>();
        Section serversSection = root.section("servers");
        for (String name : serversSection.keys()) {
            Section server = serversSection.section(name);
            if (name.isBlank() || name.contains(" ")) {
                error(server.path, "server names cannot be blank or contain spaces");
                continue;
            }
            InetSocketAddress address = parseAddress(server.path + ".address", server.string("address", null));
            String transportName = server.string("transport", "raknet");
            ServerTransport transport = ServerTransport.parse(transportName);
            if (transport == null) {
                error(server.path + ".transport", "must be raknet or nethernet");
                transport = ServerTransport.RAKNET;
            }
            if (address != null) {
                servers.put(name, new BeaconConfig.ServerEntry(name, address, server.bool("restricted", false),
                        transport));
            }
        }
        if (servers.isEmpty()) {
            error("servers", "at least one server is required");
        }

        Map<String, List<String>> groups = new LinkedHashMap<>();
        Section groupsSection = root.section("groups");
        for (String group : groupsSection.keys()) {
            if (servers.keySet().stream().anyMatch(server -> server.equalsIgnoreCase(group))) {
                error("groups." + group, "a server already has this name");
                continue;
            }
            List<String> members = knownServers("groups." + group, groupsSection.stringList(group, List.of()), servers, Map.of());
            if (members.isEmpty()) {
                error("groups." + group, "list at least one server");
            } else {
                groups.put(group, members);
            }
        }

        Section scalingSection = root.section("scaling");
        Map<String, BeaconConfig.ScalingGroup> scalingGroups = new LinkedHashMap<>();
        Section scalingGroupsSection = scalingSection.section("groups");
        for (String name : scalingGroupsSection.keys()) {
            Section group = scalingGroupsSection.section(name);
            String path = "scaling.groups." + name;
            if (servers.keySet().stream().anyMatch(server -> server.equalsIgnoreCase(name))) {
                error(path, "a server already has this name");
                continue;
            }
            String ports = group.string("ports", "19500-19599");
            int first = 0;
            int last = -1;
            try {
                String[] bounds = ports.split("-", 2);
                first = Integer.parseInt(bounds[0].trim());
                last = bounds.length > 1 ? Integer.parseInt(bounds[1].trim()) : first;
            } catch (NumberFormatException e) {
                // Reported just below.
            }
            if (first < 1 || last > 65535 || last < first) {
                error(path + ".ports", "must look like 19500-19599");
            }
            List<String> command = group.stringList("command", List.of());
            if (command.isEmpty()) {
                error(path + ".command", "is required, e.g. [java, -jar, pnx.jar]");
            }
            int min = group.integer("min", 1, 0, 1000);
            int max = group.integer("max", 5, 1, 1000);
            if (max < min) {
                error(path + ".max", "must be at least min");
            }
            scalingGroups.put(name, new BeaconConfig.ScalingGroup(group.string("template", "templates/" + name),
                    group.string("directory", "servers"), command, group.string("host", "127.0.0.1"), first, last, min, max,
                    group.decimal("scale-up-at", 0.8, 0.05, 1), group.integer("idle-seconds", 300, 10, 86_400),
                    group.integer("players-per-server", 20, 1, 100_000), group.integer("start-timeout", 120, 10, 3600),
                    group.bool("delete-on-stop", true), group.bool("stop-on-shutdown", true)));
        }
        BeaconConfig.Scaling scaling = new BeaconConfig.Scaling(scalingSection.bool("enabled", false),
                scalingSection.integer("check-interval", 5, 1, 300), Collections.unmodifiableMap(scalingGroups));
        Map<String, List<String>> routable = new LinkedHashMap<>(groups);
        scalingGroups.keySet().forEach(name -> routable.putIfAbsent(name, List.of()));

        Section routingSection = root.section("routing");
        BeaconConfig.RoutingStrategy strategy;
        try {
            strategy = BeaconConfig.RoutingStrategy.valueOf(
                    routingSection.string("strategy", "least-players").toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException e) {
            error("routing.strategy", "must be least-players, lowest-latency, random or first");
            strategy = BeaconConfig.RoutingStrategy.LEAST_PLAYERS;
        }
        BeaconConfig.Routing routing = new BeaconConfig.Routing(strategy, routingSection.bool("skip-full", true));

        List<String> tryServers = knownServers("try", root.stringList("try", List.of()), servers, routable);
        if (tryServers.isEmpty() && !servers.isEmpty()) {
            error("try", "list at least one server players join first");
        }

        Section fallbackSection = root.section("fallback");
        BeaconConfig.Fallback fallback = new BeaconConfig.Fallback(
                fallbackSection.bool("enabled", true),
                knownServers("fallback.servers", fallbackSection.stringList("servers", List.of()), servers, routable),
                fallbackSection.bool("rejoin", true),
                fallbackSection.integer("rejoin-timeout", 300, 10, 3600));

        Map<String, String> forcedHosts = new LinkedHashMap<>();
        Section forcedSection = root.section("forced-hosts");
        for (String host : forcedSection.keys()) {
            String server = forcedSection.string(host, "");
            if (!servers.containsKey(server) && !routable.containsKey(server)) {
                error("forced-hosts." + host, "unknown server or group '" + server + "'");
            } else {
                forcedHosts.put(host.toLowerCase(Locale.ROOT), server);
            }
        }

        Section forwardingSection = root.section("forwarding");
        BeaconConfig.ForwardingMode mode;
        try {
            mode = BeaconConfig.ForwardingMode.valueOf(
                    forwardingSection.string("mode", "beacon").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            error("forwarding.mode", "must be beacon, waterdog or none");
            mode = BeaconConfig.ForwardingMode.BEACON;
        }
        String secret = forwardingSection.string("secret", "");
        if (mode == BeaconConfig.ForwardingMode.BEACON && (secret.length() < 16 || secret.equals(SECRET_PLACEHOLDER))) {
            error("forwarding.secret", "must be at least 16 characters long in beacon mode");
        }
        BeaconConfig.Forwarding forwarding = new BeaconConfig.Forwarding(mode, secret,
                forwardingSection.bool("waterdog-claims", true));

        Section transferSection = root.section("transfer");
        BeaconConfig.TransferMode transferMode;
        try {
            transferMode = BeaconConfig.TransferMode.valueOf(transferSection.string("mode", "fast").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            error("transfer.mode", "must be reconnect or fast");
            transferMode = BeaconConfig.TransferMode.RECONNECT;
        }
        BeaconConfig.Transfer transfer = new BeaconConfig.Transfer(
                transferSection.string("public-address", "").trim(),
                transferSection.integer("ticket-lifetime", 30, 5, 600),
                transferMode,
                transferSection.integer("fast-timeout", 10, 2, 120));

        Section networkSection = root.section("network");
        BeaconConfig.Network network = new BeaconConfig.Network(
                networkSection.integer("threads", 0, 0, 512),
                networkSection.bool("native-transport", true),
                networkSection.integer("connect-timeout", 5000, 500, 60_000),
                networkSection.integer("login-timeout", 30, 5, 300),
                networkSection.bool("accept-newer-protocols", true),
                networkSection.bool("proxy-protocol", false),
                networkSection.integer("packet-limit", 8000, 100, 1_000_000));

        Section securitySection = root.section("security");
        BeaconConfig.Security security = new BeaconConfig.Security(
                securitySection.integer("max-connections-per-ip", 5, 0, 10_000),
                securitySection.integer("logins-per-minute", 20, 0, 100_000));

        Section healthSection = root.section("health-check");
        BeaconConfig.HealthCheck healthCheck = new BeaconConfig.HealthCheck(
                healthSection.bool("enabled", true),
                healthSection.integer("interval", 10, 1, 3600),
                healthSection.integer("timeout", 2000, 100, 60_000),
                healthSection.decimal("min-tps", 15, 0, 20),
                healthSection.bool("evacuate-on-crash", true));

        Section permissionsSection = root.section("permissions");
        Map<String, BeaconConfig.Group> permissionGroups = new LinkedHashMap<>();
        Section groupSection = permissionsSection.section("groups");
        for (String name : groupSection.keys()) {
            Section group = groupSection.section(name);
            permissionGroups.put(name, new BeaconConfig.Group(group.stringList("permissions", List.of()),
                    group.stringList("players", List.of())));
        }
        BeaconConfig.Permissions permissions = new BeaconConfig.Permissions(
                permissionsSection.stringList("operators", List.of()),
                permissionsSection.stringList("default", List.of("beacon.command.server", "beacon.command.hub")),
                Collections.unmodifiableMap(permissionGroups));

        Map<String, String> messages = new LinkedHashMap<>(defaultMessages);
        Section messagesSection = root.section("messages");
        for (String key : messagesSection.keys()) {
            messages.put(key, messagesSection.string(key, ""));
        }

        Section firewallSection = root.section("firewall");
        Section autoBan = firewallSection.section("auto-ban");
        BeaconConfig.Firewall firewall = new BeaconConfig.Firewall(
                autoBan.bool("enabled", true),
                autoBan.integer("violations", 10, 1, 1_000_000),
                autoBan.integer("window", 60, 1, 86_400),
                autoBan.integer("duration", 900, 1, 31_536_000),
                firewallSection.bool("whitelist-mode", false));

        Section geoSection = firewallSection.section("geo");
        List<Long> denyAsns = new ArrayList<>();
        for (String asn : geoSection.stringList("deny-asns", List.of())) {
            try {
                denyAsns.add(Long.parseLong(asn.trim().toUpperCase(Locale.ROOT).replace("AS", "")));
            } catch (NumberFormatException e) {
                error("firewall.geo.deny-asns", "'" + asn + "' is not an AS number");
            }
        }
        Section blocklistSection = firewallSection.section("blocklists");
        Section antiBotSection = firewallSection.section("anti-bot");
        BeaconConfig.Shield shield = new BeaconConfig.Shield(
                geoSection.string("country-database", "").trim(),
                geoSection.string("asn-database", "").trim(),
                geoSection.stringList("allow-countries", List.of()),
                geoSection.stringList("deny-countries", List.of()),
                List.copyOf(denyAsns),
                blocklistSection.stringList("sources", List.of()),
                blocklistSection.integer("refresh-hours", 12, 1, 720),
                antiBotSection.bool("enabled", true),
                antiBotSection.integer("connections-per-second", 30, 1, 1_000_000),
                antiBotSection.integer("attack-minutes", 5, 1, 1440));

        Section maintenanceSection = root.section("maintenance");
        BeaconConfig.Maintenance maintenance = new BeaconConfig.Maintenance(
                maintenanceSection.string("motd", "§cMaintenance"),
                maintenanceSection.string("sub-motd", "Back soon"));

        Section apiSection = root.section("api");
        boolean apiEnabled = apiSection.bool("enabled", false);
        String token = apiSection.string("token", "");
        if (apiEnabled && (token.length() < 16 || token.equals(API_TOKEN_PLACEHOLDER))) {
            error("api.token", "must be at least 16 characters long when the API is enabled");
        }
        BeaconConfig.Api api = new BeaconConfig.Api(apiEnabled, apiSection.string("host", "127.0.0.1"),
                apiSection.integer("port", 8080, 1, 65535), token);

        Section consoleSection = root.section("console");
        Map<String, String> levels = new LinkedHashMap<>(DEFAULT_LEVELS);
        Section levelsSection = consoleSection.section("levels");
        for (String level : levelsSection.keys()) {
            String name = level.toUpperCase(Locale.ROOT);
            if (!DEFAULT_LEVELS.containsKey(name)) {
                error("console.levels." + level, "must be one of " + String.join(", ", DEFAULT_LEVELS.keySet()));
            } else {
                levels.put(name, levelsSection.string(level, name));
            }
        }
        String timeFormat = consoleSection.string("time-format", "HH:mm:ss");
        try {
            DateTimeFormatter.ofPattern(timeFormat);
        } catch (IllegalArgumentException e) {
            error("console.time-format", "invalid pattern: " + e.getMessage());
            timeFormat = "HH:mm:ss";
        }
        BeaconConfig.Console console = new BeaconConfig.Console(
                consoleSection.bool("banner", true),
                consoleSection.string("format", "§8[§7{time}§8] {level} §8» §r{message}"),
                timeFormat,
                Collections.unmodifiableMap(levels),
                consoleSection.bool("colors", true),
                consoleSection.string("prompt", "§bbeacon §8» §r"),
                consoleSection.string("title", ""));

        Section linkSection = root.section("link");
        BeaconConfig.Link link = new BeaconConfig.Link(linkSection.bool("enabled", true),
                linkSection.string("host", "0.0.0.0"), linkSection.integer("port", 19300, 1, 65535));

        Section queueSection = root.section("queue");
        Map<String, Integer> priorities = new LinkedHashMap<>();
        Section prioritySection = queueSection.section("priorities");
        for (String permission : prioritySection.keys()) {
            priorities.put(permission, prioritySection.integer(permission, 1, 1, 1_000_000));
        }
        BeaconConfig.Queue queue = new BeaconConfig.Queue(queueSection.bool("enabled", true),
                Collections.unmodifiableMap(priorities), queueSection.integer("reserved-slots", 0, 0, 1_000_000));

        Section clusterSection = root.section("cluster");
        boolean clusterEnabled = clusterSection.bool("enabled", false);
        String clusterSecret = clusterSection.string("secret", "");
        if (clusterEnabled && (clusterSecret.length() < 16 || clusterSecret.equals(CLUSTER_SECRET_PLACEHOLDER))) {
            error("cluster.secret", "must be at least 16 characters long, and the same on every proxy");
        }
        List<String> peers = clusterSection.stringList("peers", List.of());
        for (String peer : peers) {
            int colon = peer.lastIndexOf(':');
            if (colon <= 0 || !peer.substring(colon + 1).matches("\\d{1,5}")) {
                error("cluster.peers", "'" + peer + "' must look like host:port");
            }
        }
        BeaconConfig.Cluster cluster = new BeaconConfig.Cluster(clusterEnabled,
                clusterSection.string("name", "proxy-1").trim(), clusterSection.string("host", "0.0.0.0"),
                clusterSection.integer("port", 19400, 1, 65535), clusterSecret, peers,
                clusterSection.bool("shared-player-count", true));

        Section accountsSection = root.section("accounts");
        BeaconConfig.Accounts accounts = new BeaconConfig.Accounts(
                accountsSection.string("two-factor-permission", "").trim(),
                accountsSection.integer("trust-days", 7, 0, 365),
                accountsSection.integer("verify-timeout", 120, 10, 3600));

        Section netherSection = root.section("nethernet");
        String tlsCertificate = netherSection.string("tls.certificate", "").trim();
        String tlsKey = netherSection.string("tls.key", "").trim();
        BeaconConfig.Tls tls = new BeaconConfig.Tls(
                tlsCertificate.isEmpty() ? null : tlsCertificate,
                tlsCertificate.isEmpty() ? null : tlsKey,
                netherSection.string("tls.password", "").trim());
        String modeName = netherSection.string("signaling-mode", "builtin").trim().toLowerCase(Locale.ROOT);
        BeaconConfig.SignalingMode signalingMode = switch (modeName) {
            case "builtin" -> BeaconConfig.SignalingMode.BUILTIN;
            case "nxs" -> BeaconConfig.SignalingMode.NXS;
            case "hybrid" -> BeaconConfig.SignalingMode.HYBRID;
            default -> {
                error("nethernet.signaling-mode", "must be builtin, nxs or hybrid");
                yield BeaconConfig.SignalingMode.BUILTIN;
            }
        };
        Section nxsSection = netherSection.section("nxs");
        Section locationSection = nxsSection.section("location");
        Map<String, String> location = new LinkedHashMap<>();
        for (String key : locationSection.keys()) {
            String value = locationSection.string(key, "").trim();
            if (!value.isEmpty()) {
                location.put(key, value);
            }
        }
        String nxsEndpoint = nxsSection.string("endpoint", "https://agent.warden.cloud").trim();
        if (signalingMode.nxs() && !nxsEndpoint.startsWith("https://") && !nxsEndpoint.startsWith("http://127.")
                && !nxsEndpoint.startsWith("http://localhost")) {
            error("nethernet.nxs.endpoint", "must be an https:// origin (plain http only on loopback)");
        }
        BeaconConfig.Nxs nxs = new BeaconConfig.Nxs(
                nxsSection.string("token", "").trim(),
                nxsEndpoint,
                nxsSection.bool("assisted-joins", false),
                nxsSection.bool("connection-checks", true),
                Map.copyOf(location),
                nxsSection.bool("deregister-on-shutdown", false));
        BeaconConfig.NetherNet netherNet = new BeaconConfig.NetherNet(
                netherSection.bool("enabled", true),
                netherSection.integer("port", DEFAULT_BEDROCK_PORT, 1, 65535),
                netherSection.integer("webrtc-port", 19136, 1, 65535),
                List.copyOf(netherSection.stringList("advertise-addresses", List.of())),
                List.copyOf(netherSection.stringList("stun-servers", List.of())),
                List.copyOf(netherSection.stringList("ice-servers", List.of())),
                netherSection.string("identity-domain", "beacon").trim(),
                netherSection.integer("max-connections-per-address", 8, 1, 10_000),
                netherSection.integer("max-pending-joins", 64, 1, 10_000),
                tls,
                signalingMode,
                List.copyOf(netherSection.stringList("trusted-proxies", List.of())),
                nxs);
        if (!tlsCertificate.isEmpty() && tlsKey.isEmpty()) {
            error("nethernet.tls.key", "is required when nethernet.tls.certificate is set");
        }
        if (netherNet.enabled() && netherNet.webrtcPort() == listener.port()) {
            error("nethernet.webrtc-port", "cannot be the listener port, whose UDP side RakNet holds");
        }

        Section pairingSection = root.section("pairing");
        BeaconConfig.Pairing pairing = new BeaconConfig.Pairing(pairingSection.bool("auto-accept-local", true));

        Section databaseSection = root.section("database");
        String databaseType = databaseSection.string("type", "none").trim().toLowerCase(Locale.ROOT);
        if (!databaseType.equals("none") && !databaseType.equals("sqlite") && !databaseType.equals("mysql")) {
            error("database.type", "must be none, sqlite or mysql");
        }
        if (databaseType.equals("mysql")) {
            if (databaseSection.string("host", "").trim().isEmpty()) {
                error("database.host", "is required when database.type is mysql");
            }
            if (databaseSection.string("name", "").trim().isEmpty()) {
                error("database.name", "is required when database.type is mysql");
            }
        }
        BeaconConfig.Database database = new BeaconConfig.Database(databaseType,
                databaseSection.string("file", "beacon.db").trim(),
                databaseSection.string("host", "127.0.0.1").trim(),
                databaseSection.integer("port", 3306, 1, 65535),
                databaseSection.string("name", "beacon").trim(),
                databaseSection.string("user", "beacon").trim(),
                databaseSection.string("password", ""));

        Section motdsSection = root.section("motds");
        Map<String, BeaconConfig.Motd> motds = new LinkedHashMap<>();
        for (String key : motdsSection.keys()) {
            if (!motdsSection.isSection(key)) {
                error("motds." + key, "must be a section with a motd and a sub-motd");
                continue;
            }
            Section entry = motdsSection.section(key);
            motds.put(key.toLowerCase(Locale.ROOT),
                    new BeaconConfig.Motd(entry.string("motd", ""), entry.string("sub-motd", "")));
        }

        Section chatSection = root.section("chat");
        Section announceSection = chatSection.section("announcements");
        BeaconConfig.Chat chat = new BeaconConfig.Chat(
                chatSection.integer("min-interval-millis", 1000, 0, 600_000),
                chatSection.bool("block-repeats", true),
                chatSection.integer("max-length", 256, 1, 4096),
                chatSection.stringList("blocked-words", List.of()).stream()
                        .map(word -> word.trim().toLowerCase(Locale.ROOT)).filter(word -> !word.isEmpty()).toList(),
                chatSection.string("replacement", "***"),
                chatSection.stringList("muted-commands", List.of("me", "say", "tell", "msg", "w", "whisper"))
                        .stream().map(command -> command.trim().toLowerCase(Locale.ROOT).replaceFirst("^/", "")).toList(),
                chatSection.string("network-join-message", ""),
                chatSection.string("network-leave-message", ""),
                chatSection.stringList("welcome", List.of()),
                announceSection.integer("interval-seconds", 0, 0, 86_400),
                announceSection.bool("random", false),
                announceSection.stringList("messages", List.of()),
                chatSection.integer("commands-per-second", 5, 0, 1000),
                chatSection.integer("switch-cooldown-seconds", 2, 0, 3600),
                chatSection.bool("log-commands", true));

        return new BeaconConfig(listener, root.bool("online-mode", true), root.bool("encryption", true),
                compression, Collections.unmodifiableMap(servers), tryServers, fallback, Map.copyOf(forcedHosts), forwarding, transfer, network, security, healthCheck,
                permissions, new BeaconConfig.Messages(Map.copyOf(messages)), Collections.unmodifiableMap(groups),
                routing, firewall, maintenance, api, console, link, queue, accounts, shield, cluster, scaling,
                netherNet, pairing, database, Map.copyOf(motds), chat);
    }

    private List<String> knownServers(String path, List<String> names, Map<String, BeaconConfig.ServerEntry> servers,
                                      Map<String, List<String>> groups) {
        List<String> known = new ArrayList<>();
        for (String name : names) {
            if (!servers.containsKey(name) && !groups.containsKey(name)) {
                error(path, "unknown " + (groups.isEmpty() ? "server" : "server or group") + " '" + name + "'");
            } else if (!known.contains(name)) {
                known.add(name);
            }
        }
        return List.copyOf(known);
    }

    /** Parses {@code host:port}, {@code host} or {@code [ipv6]:port}. */
    InetSocketAddress parseAddress(String path, String value) {
        if (value == null || value.isBlank()) {
            error(path, "is required");
            return null;
        }
        value = value.trim();
        String host = value;
        int port = DEFAULT_BEDROCK_PORT;
        try {
            if (value.startsWith("[")) {
                int end = value.indexOf(']');
                if (end < 0) {
                    throw new IllegalArgumentException("missing ]");
                }
                host = value.substring(1, end);
                if (end + 1 < value.length()) {
                    if (value.charAt(end + 1) != ':') {
                        throw new IllegalArgumentException("expected :port after ]");
                    }
                    port = Integer.parseInt(value.substring(end + 2));
                }
            } else if (value.indexOf(':') == value.lastIndexOf(':') && value.indexOf(':') > 0) {
                host = value.substring(0, value.indexOf(':'));
                port = Integer.parseInt(value.substring(value.indexOf(':') + 1));
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("port must be between 1 and 65535");
            }
        } catch (IllegalArgumentException e) {
            error(path, "invalid address '" + value + "': " + e.getMessage());
            return null;
        }
        // Resolved now when possible; an unresolved address is resolved again on every connection, so a
        // DNS name that changes or is not up yet still works later.
        InetSocketAddress address = new InetSocketAddress(host, port);
        return address.isUnresolved() ? InetSocketAddress.createUnresolved(host, port) : address;
    }

    private void error(String path, String message) {
        errors.add((path.isEmpty() ? "" : path + ": ") + message);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new ClassCastException("expected a section, found " + value.getClass().getSimpleName());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((k, v) -> result.put(String.valueOf(k), v));
        return result;
    }

    /** A YAML mapping with typed, validating getters. */
    private final class Section {

        private final String path;
        private final Map<String, Object> values;

        Section(String path, Map<String, Object> values) {
            this.path = path;
            this.values = values;
            presentKeys.computeIfAbsent(path, p -> new TreeSet<>()).addAll(values.keySet());
            requestedKeys.computeIfAbsent(path, p -> new TreeSet<>());
        }

        /** Reads a key, remembering it was asked for so it is not reported as unknown. */
        private Object get(String key) {
            requestedKeys.get(path).add(key);
            return values.get(key);
        }

        private String child(String key) {
            return path.isEmpty() ? key : path + "." + key;
        }

        /** Every key, for free-form sections (servers, messages...): all of them count as known. */
        List<String> keys() {
            requestedKeys.get(path).addAll(values.keySet());
            return List.copyOf(values.keySet());
        }

        Section section(String key) {
            Object value = get(key);
            if (value != null && !(value instanceof Map)) {
                error(child(key), "must be a section");
                return new Section(child(key), Map.of());
            }
            return new Section(child(key), asMap(value));
        }

        boolean isSection(String key) {
            return get(key) instanceof Map;
        }

        String string(String key, String def) {
            Object value = get(key);
            if (value == null) {
                return def;
            }
            if (value instanceof Map || value instanceof List) {
                error(child(key), "must be a single value");
                return def;
            }
            return String.valueOf(value);
        }

        boolean bool(String key, boolean def) {
            Object value = get(key);
            if (value == null) {
                return def;
            }
            if (value instanceof Boolean b) {
                return b;
            }
            error(child(key), "must be true or false");
            return def;
        }

        int integer(String key, int def, int min, int max) {
            Object value = get(key);
            if (value == null) {
                return def;
            }
            if (!(value instanceof Number number) || number.longValue() != number.doubleValue()) {
                error(child(key), "must be a whole number");
                return def;
            }
            long n = number.longValue();
            if (n < min || n > max) {
                error(child(key), "must be between " + min + " and " + max);
                return def;
            }
            return (int) n;
        }

        double decimal(String key, double def, double min, double max) {
            Object value = get(key);
            if (value == null) {
                return def;
            }
            if (!(value instanceof Number number)) {
                error(child(key), "must be a number");
                return def;
            }
            double n = number.doubleValue();
            if (n < min || n > max) {
                error(child(key), "must be between " + min + " and " + max);
                return def;
            }
            return n;
        }

        List<String> stringList(String key, List<String> def) {
            Object value = get(key);
            if (value == null) {
                return def;
            }
            if (!(value instanceof List<?> list)) {
                error(child(key), "must be a list");
                return def;
            }
            return list.stream().filter(Objects::nonNull).map(String::valueOf).toList();
        }
    }
}
