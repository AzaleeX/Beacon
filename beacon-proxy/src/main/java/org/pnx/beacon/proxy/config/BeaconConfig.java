package org.pnx.beacon.proxy.config;

import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.pnx.beacon.api.server.ServerTransport;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Immutable, validated view of {@code config.yml}. A reload builds a new instance.
 */
public record BeaconConfig(
        Listener listener,
        boolean onlineMode,
        boolean encryption,
        PacketCompressionAlgorithm compression,
        Map<String, ServerEntry> servers,
        List<String> tryServers,
        Fallback fallback,
        Map<String, String> forcedHosts,
        Forwarding forwarding,
        Transfer transfer,
        Network network,
        Security security,
        HealthCheck healthCheck,
        Permissions permissions,
        Messages messages,
        Map<String, List<String>> groups,
        Routing routing,
        Firewall firewall,
        Maintenance maintenance,
        Api api,
        Console console,
        Link link,
        Queue queue,
        Accounts accounts,
        Shield shield,
        Cluster cluster,
        Scaling scaling,
        NetherNet netherNet,
        Pairing pairing,
        Database database,
        Map<String, Motd> motds,
        Chat chat) {

    /**
     * Chat going through Beacon: moderation, anti-spam and network messages.
     *
     * @param minIntervalMillis     shortest time between two chat messages of a player (0: no limit)
     * @param blockRepeats          refuse a message identical to the player's previous one
     * @param maxLength             longest chat message accepted, in characters
     * @param blockedWords          words masked in chat, case ignored
     * @param mutedCommands         server commands a muted player cannot run either
     * @param networkJoinMessage    shown to everyone when a player joins the network, empty for none
     * @param welcome               lines sent to a player joining the network
     * @param commandsPerSecond     commands a player may send per second (0: no limit)
     * @param switchCooldownSeconds seconds between two /server, /hub, /goto of a player
     * @param logCommands           log the proxy commands players run
     */
    public record Chat(int minIntervalMillis, boolean blockRepeats, int maxLength, List<String> blockedWords,
                       String replacement, List<String> mutedCommands, String networkJoinMessage,
                       String networkLeaveMessage, List<String> welcome, int commandsPerSecond, int switchCooldownSeconds,
                       boolean logCommands) {
    }

    /**
     * The NetherNet (WebRTC) listener, alongside the RakNet one.
     *
     * @param port            TCP port of the HTTP signaling endpoint, usually the listener port number:
     *                        the UDP side of that port stays RakNet's, so there is no conflict
     * @param webrtcPort      UDP port shared by every WebRTC peer's media, next to the RakNet listener port
     * @param signalingMode   how players find the network: Beacon's own HTTP endpoint, an NXS provider, or both
     * @param trustedProxies  reverse proxies in front of signaling whose X-Forwarded-For header is believed
     */
    public record NetherNet(boolean enabled, int port, int webrtcPort, List<String> advertiseAddresses,
                            List<String> stunServers, List<String> iceServers, String identityDomain,
                            int maxConnectionsPerAddress, int maxPendingJoins, Tls tls,
                            SignalingMode signalingMode, List<String> trustedProxies, Nxs nxs) {
    }

    /** Where NetherNet players come from. */
    public enum SignalingMode {
        /** Beacon serves the HTTP signaling endpoint on {@code nethernet.port} itself. */
        BUILTIN,
        /** Beacon registers with an NXS provider, which finds players and hands their connections over. */
        NXS,
        /** Both at once: players may arrive either way. */
        HYBRID;

        public boolean builtin() {
            return this == BUILTIN || this == HYBRID;
        }

        public boolean nxs() {
            return this == NXS || this == HYBRID;
        }
    }

    /**
     * Registration with an NXS (NetherNet external signaling) provider.
     *
     * @param token                bearer token, {@code file:path} to read it from a file, or empty to register
     *                             anonymously
     * @param endpoint             HTTPS origin of the provider
     * @param assistedJoins        let the provider relay players that cannot reach webrtc-port directly
     * @param connectionChecks     let the provider check from several regions that webrtc-port is reachable
     * @param location             country / city / latitude / longitude, empty to let the provider estimate it
     * @param deregisterOnShutdown forget the registration on shutdown, for data folders that do not survive
     */
    public record Nxs(String token, String endpoint, boolean assistedJoins, boolean connectionChecks,
                      Map<String, String> location, boolean deregisterOnShutdown) {
    }

    /**
     * TLS key and certificate served on the signaling port; without them signaling is plaintext.
     * Paths are relative to the proxy folder. Retail clients accept plaintext HTTP signaling only
     * after the player confirms it in their client settings, so TLS is preferred when available.
     */
    public record Tls(String certificate, String key, String password) {
    }

    /** Automatic pairing of Beacon-PNX servers on the link. */
    public record Pairing(boolean autoAcceptLocal) {
    }

    /**
     * Optional SQL storage for player accounts and bans, instead of the JSON files.
     * Select with {@code type: none | sqlite | mysql}; {@code file} is the SQLite database file
     * relative to the proxy folder, the other keys describe the MySQL connection.
     */
    public record Database(String type, String file, String host, int port, String name, String user,
                           String password) {
    }

    /** A server-list entry used for one group (or forced host) instead of the default listener MOTD. */
    public record Motd(String motd, String subMotd) {
    }

    public record Scaling(boolean enabled, int checkIntervalSeconds, Map<String, ScalingGroup> groups) {
    }

    /**
     * How one group grows and shrinks.
     *
     * @param template   folder copied for every new server, relative to the proxy folder
     * @param directory  folder the servers are created in
     * @param command    command starting a server; {@code {port}} and {@code {name}} are filled in
     * @param scaleUpAt  share of the group's capacity in use (0-1) at which a server is added
     */
    public record ScalingGroup(String template, String directory, List<String> command, String host, int firstPort,
                               int lastPort, int min, int max, double scaleUpAt, int idleSeconds, int playersPerServer,
                               int startTimeoutSeconds, boolean deleteOnStop, boolean stopOnShutdown) {

        public String ports() {
            return firstPort + "-" + lastPort;
        }
    }

    /**
     * @param name              this proxy's name in the cluster, unique
     * @param peers             host:port of the other proxies
     * @param sharedPlayerCount show the whole cluster's player count in the server list
     */
    public record Cluster(boolean enabled, String name, String host, int port, String secret, List<String> peers,
                          boolean sharedPlayerCount) {
    }

    /**
     * Network-level firewall rules.
     *
     * @param countryDatabase DB-IP country CSV, relative to the proxy folder; empty for none
     * @param asnDatabase     DB-IP ASN CSV; empty for none
     * @param allowCountries  when not empty, only these countries may join
     * @param blocklists      files or URLs of reputation lists
     * @param connectionsPerSecond new connections per second that turn attack mode on
     */
    public record Shield(String countryDatabase, String asnDatabase, List<String> allowCountries,
                         List<String> denyCountries, List<Long> denyAsns, List<String> blocklists,
                         int blocklistRefreshHours, boolean antiBot, int connectionsPerSecond, int attackMinutes) {
    }

    /**
     * @param twoFactorPermission players holding it must use two-factor authentication (empty: nobody must)
     * @param trustDays           days an address stays trusted after a correct code
     * @param verifyTimeoutSeconds time a locked player has to type their code
     */
    public record Accounts(String twoFactorPermission, int trustDays, int verifyTimeoutSeconds) {
    }

    /**
     * @param priorities    priority of the players holding each permission; the highest they hold counts
     * @param reservedSlots slots above the player limit for players with a priority
     */
    public record Queue(boolean enabled, Map<String, Integer> priorities, int reservedSlots) {
    }

    /** The Beacon link with each server's Beacon-PNX plugin. */
    public record Link(boolean enabled, String host, int port) {
    }

    public enum RoutingStrategy {
        FIRST,
        LEAST_PLAYERS,
        LOWEST_LATENCY,
        RANDOM
    }

    public record Routing(RoutingStrategy strategy, boolean skipFull) {
    }

    /**
     * @param autoBan        ban addresses that keep hitting the connection or login limits
     * @param violations     limit hits within {@code windowSeconds} that trigger an automatic ban
     * @param banSeconds     length of an automatic ban
     * @param whitelistMode  only addresses on the allow list may connect
     */
    public record Firewall(boolean autoBan, int violations, int windowSeconds, int banSeconds, boolean whitelistMode) {
    }

    public record Maintenance(String motd, String subMotd) {
    }

    public record Api(boolean enabled, String host, int port, String token) {
    }

    /**
     * @param format console line layout with {@code {time}}, {@code {level}}, {@code {logger}},
     *               {@code {thread}} and {@code {message}} placeholders
     * @param levels text shown for each level name
     * @param title  window title template, empty to leave the title alone
     */
    public record Console(boolean banner, String format, String timeFormat, Map<String, String> levels,
                          boolean colors, String prompt, String title) {
    }

    /** Whether {@code name} is a group rather than a server; a scaled group is one even with no fixed member. */
    public boolean isGroup(String name) {
        return groups.keySet().stream().anyMatch(group -> group.equalsIgnoreCase(name))
                || scaling.groups().keySet().stream().anyMatch(group -> group.equalsIgnoreCase(name));
    }

    /** Members of the group {@code name}, empty when it is not a group. */
    public List<String> group(String name) {
        return groups.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(List.of());
    }

    public record Listener(String host, int port, String motd, String subMotd, int maxPlayers) {
    }

    /** @param transport how Beacon connects to the server: RakNet, or NetherNet for recent BDS builds */
    public record ServerEntry(String name, InetSocketAddress address, boolean restricted, ServerTransport transport) {
    }

    /**
     * @param rejoin        send players back to a server that went down once it is up again
     * @param rejoinSeconds how long to wait for the server to come back
     */
    public record Fallback(boolean enabled, List<String> servers, boolean rejoin, int rejoinSeconds) {
    }

    public enum ForwardingMode {
        BEACON,
        WATERDOG,
        NONE
    }

    public record Forwarding(ForwardingMode mode, String secret, boolean waterdogClaims) {

        public byte[] secretBytes() {
            return secret.getBytes(StandardCharsets.UTF_8);
        }
    }

    public enum TransferMode {
        /** The client reconnects through the proxy: a loading screen, but always reliable. */
        RECONNECT,
        /** The connection stays; the world is swapped in place. Experimental. */
        FAST
    }

    public record Transfer(String publicAddress, int ticketLifetimeSeconds, TransferMode mode, int fastTimeoutSeconds) {
    }

    public record Network(int threads, boolean nativeTransport, int connectTimeoutMillis, int loginTimeoutSeconds,
                          boolean acceptNewerProtocols, boolean proxyProtocol, int packetLimit) {
    }

    /**
     * @param maxPendingLogins connections still logging in, all addresses together, before new ones are
     *                         refused (0: no limit): a flood from many addresses cannot exhaust the proxy
     */
    public record Security(int maxConnectionsPerIp, int loginsPerMinute, int maxPendingLogins) {
    }

    /**
     * @param minTps          linked servers below this TPS are avoided by routing (0 turns it off)
     * @param evacuateOnCrash move players as soon as a linked server's process dies
     */
    public record HealthCheck(boolean enabled, int intervalSeconds, int timeoutMillis, double minTps,
                              boolean evacuateOnCrash) {
    }

    /**
     * @param groups permission groups, by name
     */
    public record Permissions(List<String> operators, List<String> defaults, Map<String, Group> groups) {
    }

    /**
     * @param permissions granted to the members
     * @param players     member names or XUIDs
     */
    public record Group(List<String> permissions, List<String> players) {
    }

    public record Messages(Map<String, String> values) {

        /**
         * Returns the message for {@code key} with {@code {name}} placeholders replaced, given as
         * name/value pairs.
         */
        public String get(String key, String... placeholders) {
            String message = values.getOrDefault(key, key);
            for (int i = 0; i + 1 < placeholders.length; i += 2) {
                message = message.replace("{" + placeholders[i] + "}", placeholders[i + 1]);
            }
            return message;
        }

        public String prefixed(String key, String... placeholders) {
            return values.getOrDefault("prefix", "") + get(key, placeholders);
        }
    }

    /** Servers used as fallback, in order. */
    public List<String> fallbackServers() {
        return fallback.servers().isEmpty() ? tryServers : fallback.servers();
    }
}
