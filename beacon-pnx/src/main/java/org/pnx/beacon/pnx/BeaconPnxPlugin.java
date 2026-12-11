package org.pnx.beacon.pnx;

import org.pnx.beacon.forwarding.ForwardingCodec;
import org.pnx.beacon.forwarding.ForwardingData;
import org.pnx.beacon.forwarding.ForwardingException;
import org.powernukkitx.Player;
import org.powernukkitx.event.EventHandler;
import org.powernukkitx.event.EventPriority;
import org.powernukkitx.event.Listener;
import org.powernukkitx.event.block.BlockBreakEvent;
import org.powernukkitx.event.block.BlockPlaceEvent;
import org.powernukkitx.event.entity.EntityDamageByEntityEvent;
import org.powernukkitx.event.player.PlayerChatEvent;
import org.powernukkitx.event.player.PlayerCommandPreprocessEvent;
import org.powernukkitx.event.player.PlayerDropItemEvent;
import org.powernukkitx.event.player.PlayerInteractEvent;
import org.powernukkitx.event.player.PlayerJoinEvent;
import org.powernukkitx.command.Command;
import org.powernukkitx.command.CommandSender;
import org.powernukkitx.event.player.PlayerLoginEvent;
import org.powernukkitx.event.player.PlayerMoveEvent;
import org.powernukkitx.event.player.PlayerQuitEvent;
import org.powernukkitx.network.process.auth.ProxyAuthProvider;
import org.powernukkitx.plugin.PluginBase;
import org.powernukkitx.utils.Config;

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Companion plugin of the Beacon proxy for PowerNukkitX.
 * <p>
 * Beacon re-signs each player's identity with its own key, which PowerNukkitX treats as an offline login.
 * This plugin tells PowerNukkitX to accept such logins, then checks every one of them carries forwarding
 * data signed with the secret shared with the proxy, so the only way in is through Beacon. It also hands
 * the player's real IP to the server.
 */
public final class BeaconPnxPlugin extends PluginBase implements Listener {

    private static final String PLACEHOLDER_SECRET = "paste-the-secret-from-beacon-config-yml";
    /** How long after the proxy announced a switch the player's quit still counts as one. */
    private static final long SWITCH_NOTICE_MILLIS = 30_000;
    private static volatile BeaconPnxPlugin instance;

    /** Set once the proxy refused a pairing request, so the plugin stops asking on every reconnect. */
    private volatile boolean pairingDenied;

    private final Map<UUID, ForwardingData> forwarded = new ConcurrentHashMap<>();
    /** Players the proxy froze until they pass two-factor authentication. */
    private final Set<UUID> frozen = ConcurrentHashMap.newKeySet();
    /** Players the proxy is moving to another server, with when it said so. */
    private final Map<UUID, Long> switchingAway = new ConcurrentHashMap<>();
    private boolean hideSwitchMessages;
    private final ProxyAuthProvider authProvider = new ProxyAuthProvider() {
        @Override
        public boolean isUnsignedLoginAllowed() {
            return true;
        }
    };
    private byte[] secret;
    private boolean requireForwarding;
    private Duration maxAge;
    private String kickMessage;
    private Field socketAddressField;
    private volatile BeaconLink link;

    /**
     * The Beacon link of this server: messages, shared data and the proxy's commands. Empty when the plugin
     * is not enabled or the link is turned off in its config.
     */
    public static Optional<BeaconLink> getLink() {
        BeaconPnxPlugin plugin = instance;
        return plugin == null ? Optional.empty() : Optional.ofNullable(plugin.link);
    }

    /**
     * Saves the fact that the proxy accepted this server: the shared secret and this server's name in
     * Beacon's list. Called on the link thread when the proxy answers a pairing request.
     */
    void onPaired(String secret, String serverName) {
        Config config = getConfig();
        synchronized (this) {
            config.set("secret", secret);
            config.set("link.server-name", serverName);
            config.save();
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        getLogger().info("Saved the secret the proxy gave this server; it is linked as '" + serverName + "'");
    }

    void onPairingDenied() {
        getLogger().warning("The proxy denied this server's pairing request. Ask its operator to run "
                + "'pair accept <id>' on the proxy console; the link is disabled until this server restarts.");
        pairingDenied = true;
    }

    /** Data Beacon forwarded for {@code player}, empty if the player did not join through Beacon. */
    public static Optional<ForwardingData> getForwardingData(Player player) {
        BeaconPnxPlugin plugin = instance;
        return plugin == null ? Optional.empty() : Optional.ofNullable(plugin.forwarded.get(player.getUniqueId()));
    }

    /**
     * The server {@code player} came from when Beacon moved them here from another server of the
     * network; empty when they joined the network on this server (or the proxy did not say).
     */
    public static Optional<String> getPreviousServer(Player player) {
        return getForwardingData(player).filter(ForwardingData::switching).map(ForwardingData::fromServer)
                .filter(name -> !name.isEmpty());
    }

    /** Whether {@code player} came from another server of the network rather than joining it here. */
    public static boolean hasSwitchedIn(Player player) {
        return getForwardingData(player).map(ForwardingData::switching).orElse(false);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("beaconpnx")) {
            return false;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("player")) {
            Player player = getServer().getPlayerExact(args[1]);
            ForwardingData data = player == null ? null : forwarded.get(player.getUniqueId());
            if (data == null) {
                sender.sendMessage("§c" + args[1] + " is not online through Beacon.");
                return true;
            }
            sender.sendMessage(String.join("\n",
                    "§b§l" + data.name() + " §r§8(" + (data.online() ? "Xbox Live" : "offline") + ")",
                    " §8» §7Address §f" + data.address() + ":" + data.port(),
                    " §8» §7XUID §f" + (data.xuid().isEmpty() ? "-" : data.xuid()) + "   §7UUID §f" + data.uuid(),
                    " §8» §7Came " + (data.switching()
                            ? "from §6" + (data.fromServer().isEmpty() ? "another server" : data.fromServer())
                            : "§fstraight into the network"),
                    " §8» §7Frozen " + (frozen.contains(data.uuid()) ? "§cyes" : "§ano")));
            return true;
        }
        BeaconLink current = link;
        sender.sendMessage(String.join("\n",
                "§b§lBeacon-PNX §r§f" + getDescription().getVersion(),
                " §8» §7Forwarding " + (secret == null ? "§cno secret" : "§aready")
                        + (requireForwarding ? " §8(required)" : " §e(optional)"),
                " §8» §7Link " + (current == null ? "§8off"
                        : current.isConnected() ? "§aconnected §8as §f" + current.getServerName().orElse("?") : "§econnecting"),
                " §8» §7Players through Beacon §f" + forwarded.size() + "   §7Frozen §f" + frozen.size(),
                " §8» §7Hide switch messages " + (hideSwitchMessages ? "§aon" : "§8off"),
                "§8/beaconpnx player <name> for one player"));
        return true;
    }

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();
        reloadConfig();
        Config config = getConfig();
        String secretValue = config.getString("secret", "").trim();
        requireForwarding = config.getBoolean("require-forwarding", true);
        hideSwitchMessages = config.getBoolean("hide-switch-messages", true);
        maxAge = Duration.ofSeconds(Math.max(5, config.getInt("max-age", 30)));
        kickMessage = config.getString("kick-message", "Please join through the network address.");

        if (secretValue.length() < 16 || secretValue.equals(PLACEHOLDER_SECRET)) {
            secret = null;
            getLogger().error("No secret configured: copy forwarding.secret from Beacon's config.yml into "
                    + "plugins/Beacon-PNX/config.yml." + (requireForwarding ? " Every login is refused until then." : ""));
        } else {
            secret = secretValue.getBytes(StandardCharsets.UTF_8);
        }
        if (!requireForwarding) {
            getLogger().warning("require-forwarding is off: anyone who can reach this server directly can join "
                    + "under any name. Make sure only the proxy can reach it.");
        }

        socketAddressField = null;
        if (config.getBoolean("override-player-address", true)) {
            try {
                Field field = Player.class.getDeclaredField("socketAddress");
                field.setAccessible(true);
                socketAddressField = field;
            } catch (ReflectiveOperationException | RuntimeException e) {
                getLogger().warning("Cannot override player addresses on this PowerNukkitX version: " + e);
            }
        }

        if (getServer().getProxyAuthProvider() != null && getServer().getProxyAuthProvider() != authProvider) {
            getLogger().warning("Replacing the proxy auth provider installed by another plugin");
        }
        getServer().setProxyAuthProvider(authProvider);
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("Accepting players from Beacon" + (requireForwarding ? " only" : ""));
        startLink(config);
    }

    private void startLink(Config config) {
        if (!config.getBoolean("link.enabled", true)) {
            return;
        }
        if (secret == null) {
            if (pairingDenied) {
                getLogger().warning("Not connecting to the Beacon link again: the proxy denied the pairing "
                        + "request. Restart this server to ask once more.");
                return;
            }
            if (!config.getBoolean("pairing", true)) {
                getLogger().warning("The Beacon link needs the secret too; it stays off until the secret is set");
                return;
            }
            getLogger().info("No secret yet: asking the Beacon proxy to pair this server");
        }
        String address = config.getString("link.address", "127.0.0.1:19300").trim();
        int colon = address.lastIndexOf(':');
        int port;
        try {
            port = colon < 0 ? 19300 : Integer.parseInt(address.substring(colon + 1));
        } catch (NumberFormatException e) {
            getLogger().error("link.address must look like host:port, not " + address);
            return;
        }
        String host = colon < 0 ? address : address.substring(0, colon);
        link = new BeaconLink(this, InetSocketAddress.createUnresolved(host, port),
                config.getString("link.server-name", "").trim(), secret);
        link.start();
    }

    @Override
    public void onDisable() {
        if (link != null) {
            link.stop();
            link = null;
        }
        if (getServer().getProxyAuthProvider() == authProvider) {
            getServer().setProxyAuthProvider(null);
        }
        forwarded.clear();
        instance = null;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onLogin(PlayerLoginEvent event) {
        Player player = event.getPlayer();
        ForwardingData data;
        try {
            data = verify(player);
        } catch (ForwardingException e) {
            if (requireForwarding) {
                getLogger().warning("Refused " + player.getName() + " from " + player.getAddress() + ": " + e.getMessage());
                event.setKickMessage(kickMessage);
                event.setCancelled(true);
            }
            return;
        }

        if (getServer().getIPBans().isBanned(data.address())) {
            var entry = getServer().getIPBans().getEntires().get(data.address());
            String reason = entry == null ? "" : entry.getReason();
            event.setKickMessage(reason == null || reason.isEmpty() ? "You are banned" : "You are banned. Reason: " + reason);
            event.setCancelled(true);
            return;
        }

        forwarded.put(player.getUniqueId(), data);
        if (socketAddressField != null) {
            try {
                // An IP literal: no DNS lookup happens here.
                socketAddressField.set(player, new InetSocketAddress(InetAddress.getByName(data.address()), data.port()));
            } catch (IllegalAccessException | UnknownHostException e) {
                getLogger().warning("Cannot set the address of " + player.getName() + ": " + e);
            }
        }
    }

    private ForwardingData verify(Player player) throws ForwardingException {
        if (secret == null) {
            throw new ForwardingException("no secret configured");
        }
        Player.PlayerInfo info = player.getPlayerInfo();
        Object token = info.getClientChainData().getRawClaims().get(ForwardingCodec.CLAIM);
        ForwardingData data = ForwardingCodec.decode(token instanceof String s ? s : null, secret, maxAge,
                System.currentTimeMillis());
        var identity = info.getIdentityClaims().extraData;
        if (!data.name().equals(identity.displayName)
                || !data.xuid().equals(Objects.requireNonNullElse(identity.xuid, ""))) {
            throw new ForwardingException("forwarded identity does not match the login");
        }
        return data;
    }

    /** Called by the link: the proxy moves this player to another server of the network. */
    void markSwitching(UUID player) {
        long now = System.currentTimeMillis();
        switchingAway.values().removeIf(at -> now - at > SWITCH_NOTICE_MILLIS);
        switchingAway.put(player, now);
    }

    /** Called by the link: the switch was refused, the player stays. */
    void unmarkSwitching(UUID player) {
        switchingAway.remove(player);
    }

    /** "joined the game" means nothing when the player only came from another server of the network. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onJoin(PlayerJoinEvent event) {
        ForwardingData data = forwarded.get(event.getPlayer().getUniqueId());
        if (hideSwitchMessages && data != null && data.switching()) {
            event.setJoinMessage("");
        }
    }

    /** Nor does "left the game" when the player only goes to another server of the network. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onSwitchQuit(PlayerQuitEvent event) {
        Long at = switchingAway.remove(networkId(event.getPlayer()));
        if (hideSwitchMessages && at != null && System.currentTimeMillis() - at <= SWITCH_NOTICE_MILLIS) {
            event.setQuitMessage("");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = networkId(event.getPlayer());
        forwarded.remove(event.getPlayer().getUniqueId());
        frozen.remove(id);
    }

    /**
     * The id Beacon knows {@code player} by: the one in its forwarding data. The server may give the
     * player another one (offline mode, its own login), and Beacon's link messages name the network's.
     */
    UUID networkId(Player player) {
        ForwardingData data = forwarded.get(player.getUniqueId());
        return data == null ? player.getUniqueId() : data.uuid();
    }

    void setFrozen(UUID player, boolean freeze) {
        if (freeze) {
            frozen.add(player);
        } else {
            frozen.remove(player);
        }
    }

    /** Whether the proxy froze this player (two-factor authentication pending). */
    public static boolean isFrozen(Player player) {
        BeaconPnxPlugin plugin = instance;
        return plugin != null && plugin.frozen.contains(plugin.networkId(player));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (frozen.contains(networkId(event.getPlayer()))) {
            var from = event.getFrom();
            var to = event.getTo();
            // Looking around is fine; walking away is not.
            if (from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ()) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        cancelIfFrozen(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        cancelIfFrozen(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        cancelIfFrozen(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        cancelIfFrozen(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(PlayerChatEvent event) {
        cancelIfFrozen(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        cancelIfFrozen(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player) {
            cancelIfFrozen(player, event);
        }
    }

    private void cancelIfFrozen(Player player, org.powernukkitx.event.Event event) {
        if (frozen.contains(networkId(player))) {
            event.setCancelled(true);
        }
    }
}
