# Changelog

All notable changes to Beacon are documented here.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and Beacon uses
[Semantic Versioning](https://semver.org/spec/v2.0.0.html):

- **MAJOR** — a change that needs action when upgrading: config keys renamed or removed, plugin API
  breaks, a Beacon-PNX that must be updated at the same time.
- **MINOR** — new features, new Bedrock versions, new config sections (added automatically).
- **PATCH** — fixes only, drop-in replacement.

Write every change under **[Unreleased]** as it is merged, in the section that fits:
`Added`, `Changed`, `Deprecated`, `Removed`, `Fixed`, `Security`, and `Upgrade notes` for anything an
operator must do by hand. A paragraph right under a version heading becomes the release summary.
`python .github/scripts/release.py prepare <major|minor|patch>` turns [Unreleased] into the release entry.

## [Unreleased]

## [0.0.1] - 2026-12-15

First public release of Beacon: a Bedrock proxy built for PowerNukkitX, compatible with other Bedrock
server software, serving RakNet and NetherNet (WebRTC) players from one address.

### Added

- Beacon refuses to start on a data directory another Beacon already uses (`.beacon.lock`, held by the OS and freed even after a crash): two proxies on one folder overwrote each other's bans, accounts and mutes.
- Proxy core: one public address for several servers, `/server`, `/hub`, fallback servers, automatic
  return after a crash or restart, forced hosts and server groups balanced by player count or latency.
- Signed forwarding of identity, XUID, UUID and real address, verified by the Beacon-PNX companion
  plugin; WaterdogPE-compatible claims for plugins that read them.
- Beacon-PNX: server pairing that hands each PowerNukkitX server its forwarding secret, and the
  Beacon Link channel (live health, crash detection, plugin messages, shared data, remote commands).
- NetherNet (WebRTC) transport next to RakNet on the listener port, with operator identity, TLS
  signaling and NAT traversal options.
- NetherNet signaling modes `builtin`, `nxs` and `hybrid`: registration with an NXS external signaling
  provider, which finds players and hands their connections to Beacon.
- Backend servers reachable over NetherNet (`servers.<name>.transport: nethernet`) for Bedrock
  Dedicated Server 1.26.60+.
- `nethernet.trusted-proxies` for reverse proxies in front of NetherNet signaling.
- Storage of accounts and bans in SQLite or MySQL, per-group MOTD, maintenance mode, firewall with
  IP/CIDR bans, countries and reputation, anti-bot, queues, two-factor accounts and whitelist.
- Multi-proxy cluster, auto-scaling of backend servers and fast server transfers (experimental).
- REST, WebSocket and Prometheus API; customizable console; Java plugin API (`beacon-api`).
- Interactive first-run setup wizard (`java -jar Beacon.jar --wizard`).
- `java -jar Beacon.jar --version` (and `--version --json`) prints the build's version and what it
  is compatible with.
- `java -jar Beacon.jar --help`; an unknown option prints the help instead of starting.
- Misspelt or misplaced `config.yml` keys are reported at startup and on `breload`, with the closest
  known key (`unknown setting 'listener.max-player' is ignored, did you mean 'max-players'?`), instead
  of being ignored silently.
- `start.sh` and `start.bat` with every release: they check for Java 25 and set the memory
  (`BEACON_MEMORY`).
- `Dockerfile` and `docker-compose.yml`: Beacon in a container, as an unprivileged user, with its data
  in a volume.
- The first time a backend server does not answer, the log says what to check.
- Support for PowerNukkitX 3.0.8 and Bedrock 1.26.70 (protocol 2259).
- Packet trace: `<Logger name="beacon.packets" level="TRACE"/>` in `log4j2.xml` logs every packet in and
  out, one line each, to see what a client or a server really sent.
- Beacon-PNX `hide-switch-messages` (on by default): no more "joined the game" / "left the game" when
  a player only moves between servers of the network (`/server`, `/hub`, fallback, return after a
  crash). Joining and leaving the network are still announced. Signed forwarding carries an optional
  `sw` field for it, which older Beacon-PNX versions ignore.
- Nightly CI: the `nightly` pre-release is updated in place (notes edited, assets replaced) instead of
  being deleted and recreated. The `nightly` tag moves to the new commit unless the
  `NIGHTLY_MOVE_TAG` repository variable is `false` or the manual run's `move-tag` box is unticked.
- Chat moderation (`chat` section, added to existing configs): anti-flood (`min-interval-millis`),
  repeated-message block, maximum length, blocked words masked as whole words (case and accent
  aware), commands rate limit (`commands-per-second`) and logging of the commands players run.
- Network mutes: `/gmute <player> [duration|perm] [reason]`, `/gunmute`, `/mutelist`. A muted player
  can neither chat nor use the commands of `chat.muted-commands` (`/me`, `/say`, `/tell`…). Mutes are
  saved in `chat.json` and expire on their own with a notice.
- `/ignore <player|list>`, `/msgtoggle`, `/socialspy` (`beacon.command.socialspy`) for private
  messages; `/staffchat` without a message toggles staff mode, where all chat goes to the staff.
- Welcome lines after spawning and network join/leave messages (not on server switches).
- `chat.switch-cooldown-seconds`: delay between two server switches of a player.
- New commands: `/ping [player]`, `/goto <player>`, `/pull <player>`, `/pinfo <player>`,
  `/kickall [server] [reason]`, `/clearchat [server]`, `/alerttitle <title> [| subtitle]`, `/uptime`,
  and `/glist [server]` for one server.
- An unknown server in `/server` suggests the closest name ("Did you mean games?").
- Player latency for NetherNet players, measured by Beacon (it was -1): `/ping`, `/pinfo`, REST API.
- Plugin API: `PlayerChatEvent` (cancel or rewrite a chat message) and `PlayerCommandEvent` (cancel a
  command, proxy or server).
- REST: `GET /api/health` without a token (for load balancers and Docker health checks),
  `GET/POST /api/mutes`, `DELETE /api/mutes/{name}`, title broadcasts (`title`, `subtitle`) and a
  `title` player action. Prometheus: `beacon_mutes`, `beacon_chat_messages_total`,
  `beacon_chat_refused_total`, `beacon_commands_refused_total`.
- Signed forwarding names the server a player switched from (optional `from` field); Beacon-PNX gives
  it to plugins with `BeaconPnxPlugin.getPreviousServer(player)` and `hasSwitchedIn(player)`.
- Backpressure: while a player's connection is full (a world download on a slow link), Beacon stops
  reading the server instead of queuing everything in memory, and the other way round; reading always
  resumes within 2 s even if the transport never reports it can send again.
- Network thread watchdog: a network thread stuck for 2 s or more is logged with its stack (the code at
  fault), and logged again once it runs; `/beacon` shows the memory and the network delay.
- Prometheus: `beacon_network_lag_milliseconds`, `beacon_network_lag_max_milliseconds`,
  `beacon_network_stalls_total`, `beacon_backpressure_pauses_total`, `beacon_jvm_memory_used_bytes`,
  `beacon_jvm_memory_max_bytes`, `beacon_jvm_threads`, `beacon_netty_direct_memory_bytes`.
- Beacon-PNX `/beaconpnx` (`beacon.pnx.status`): forwarding and link state, and
  `/beaconpnx player <name>` for what Beacon forwarded about a player (including where they came from).
- `security.max-pending-logins` (200): connections still logging in, all addresses together; past it new
  ones are refused until some finish, so a flood from many addresses cannot exhaust the proxy.
  Prometheus: `beacon_pending_logins`.

### Changed

- A server that links is checked at once (and again 2 s later if it is not up yet) instead of at the next health check: players waiting to go back to it after a restart, and its queue, no longer wait out the interval.
- The Beacon Link has a heartbeat: the proxy sends a `ping` every 5 s, and Beacon-PNX drops a link that stays silent for 20 s and reconnects. A proxy host that vanished without closing the connection (power cut, network split) used to leave the server on a dead link until TCP gave up, minutes later. Older Beacon-PNX builds ignore the ping; with an older proxy, Beacon-PNX applies no timeout.
- Queues: the lines of all servers are built in one pass each second, instead of one pass over every waiting player per server.
- Entity id swapping after a fast switch reads each movement packet in one pass over its bytes, without a bounds and reference-count check per byte.
- Server, command and player lookups no longer lock: the server list and the command table are published as snapshots rebuilt on each (rare) change, and every login finds an older session of the same player through an XUID index instead of scanning every player.
- The signed backend login (which carries the skin, up to about a megabyte) is dropped once sent instead of being kept for the whole stay on each server.
- Cluster peers receive queued messages in bursts, one write per burst instead of one flush per message.
- Auto scaling pings every starting server at once instead of one after the other under its lock, and finds a free port in one pass.
- The firewall's periodic cleanup copies only the expired bans, not the whole list; the allow-list check and `/msg` ignore checks no longer build streams.
- The login sent to a server is signed on a virtual thread while the connection to it opens. It carries the player's skin, and signing it took up to 8 ms of the network thread that every other player on it shares, at each server switch.
- Bans and unbans take the same time with 10 bans or 100 000. Before, each automatic ban during a flood copied the whole list and parsed every ban again, on a network thread.
- A message to every linked server (shared data change, broadcast) is written as JSON once, not once per server; an API event reaches every WebSocket client from one encoded buffer.
- A player's place in a queue is counted instead of sorting the whole line at each join.
- A server switch skips its reachability ping when the target's Beacon link reported in the last 5 seconds (Beacon-PNX reports every 2): about 35 ms less per switch, more for a NetherNet server, whose check is an HTTP probe.
- Permission checks use an index built once per configuration (operators, defaults, group members) instead of scanning every group's member list on each check; checks run several times per chat message and once per command whenever a server sends its command list.
- Database: a batch of rows is one transaction (SQLite synced the disk once per row); MySQL sends batches as one statement and gives up after 5 s to connect or 30 s on a query instead of blocking the save thread; SQLite waits up to 5 s on a lock and syncs less often in WAL mode, still crash-safe.
- Refusals caused by remote peers (too many connections, banned or geo-blocked addresses, wrong cluster or link secret, too many API connections) are logged at most 10 to 20 times a minute, with the number dropped, so a flood cannot fill the disk.
- A RakNet health check or switch to a server whose port is closed answers at once (ICMP port unreachable) instead of waiting for the whole timeout.
- Finding an online player by name (commands, API, cluster) is a map lookup instead of a scan of every player; the network player count shown on server-list pings no longer copies the cluster's player lists.
- Batches under 256 bytes go out uncompressed (protocol 649 and later), to players and to servers alike, and clients are told the same threshold: movement, entity updates and the like no longer cost a deflate (and an inflate) each.
- Every firewall change (manual bans typed in game or sent by the API, unbans, allow list, expiry) is written in the background, in order and coalesced, never on a network thread; flushed on shutdown.
- `/gmute` and `/gunmute` no longer write `chat.json` on the spot: the chat tick saves it within a second.
- Player-ban lookups at login only look at player bans, not at every address ban a flood left.
- WebSocket event clients of the REST API that stop reading are dropped past 1 MB waiting, instead of queueing without limit.
- The world tracker forgets entities on a dimension change (the client drops them itself) and keeps at most 16 384, so long sessions no longer grow it.
- The firewall indexes its bans: the check made on every connection no longer parses each ban, however many there are.
- Automatic (flood) bans are written to disk and to the database in the background, coalesced, instead of on the network thread; they are flushed on shutdown.
- The cluster port accepts at most 64 connections at a time.
- The network watchdog also watches the Beacon link's thread.
- The `/r` partner of a player is forgotten when they leave the network.
- The setup wizard is rewritten: six steps with a progress bar, a review where any step can be changed,
  `<` to go back, `?` for help and `q` to quit at every question. It pings each server to pick RakNet
  or NetherNet by itself (it used to write every server as RakNet), checks names and addresses, keeps
  the comments of the default config, moves the NetherNet port with the listener port, writes the file
  atomically after checking it loads, and says what to do next (the Beacon-PNX secret, the address to
  join). Symbols fall back to what old Windows consoles can show; without a real terminal it is skipped.
- Fast switching looks up the ids of the packets it follows once per player instead of on every packet.
- One lost health-check ping no longer takes an online server out of routing: two in a row are needed.
  Likewise a server whose link drops is only evacuated when two pings fail.
- A Beacon-PNX link that stops reading (16 MB waiting) is closed instead of growing in memory; the plugin
  reconnects.
- Relaying is cheaper per packet: packet ids are resolved once per player and tested in tables instead
  of hashed sets, registries are only checksummed when the packet is one, the entity-id scan of fast
  switching reads each packet once whatever the number of ids, and the chat filter is one pattern.
- An event handler that never returns no longer holds what waits for it (chat, commands, logins, server
  switches): after 10 s Beacon goes on without it and names the handler. A cancellable event (login,
  server pre-connect, chat, command) is then refused, never let through unchecked. A handler slower
  than 500 ms is reported.
- Logins are verified a bounded number at a time, so a login flood cannot take the CPU from the players
  already in; peer-caused log lines (bad packets, rejected logins) are limited to 20 a minute each, with
  the number hidden.
- REST API: an HTTP connection idle for 60 s is closed (WebSocket clients stay), at most 256 connections
  are open at once, and `POST /api/players/{name}/send` answers `pending` after 30 s instead of waiting.
- `start.sh` and `start.bat` pre-touch the heap (`-XX:+AlwaysPreTouch`).
- At most 32 messages are kept for a player who has not spawned yet.

### Removed

- Automatic chat announcements (`chat.announcements`): an existing section is reported as ignored.

### Fixed

- Fast transfer: what the previous server left on screen stayed there on the next one: a title, a fog, a camera effect, hidden HUD elements (the hotbar stayed hidden) or an open form. When the previous server used any of them, Beacon now clears it during the switch; it is only noticed from the packet id, so relaying costs nothing more.
- `/server <name>` for the server the player is already on started a switch to it: it now answers that the player is already connected.
- The automatic return to a restarted server gave up when its first attempt could not start (server not reachable yet, a switch in progress): it is tried again until the return delay runs out.
- The chat anti-spam kept a counter for every player who ever spoke, forever: idle counters are now forgotten.
- `/scale <group> <anything but up>` stopped a server: only `up` and `down` are accepted, anything else shows the usage.
- `POST /api/players/{name}/message` with an empty message sent an empty line: it is now refused with `400`.
- Selectors in Beacon commands: the client offers `@s @p @r @a @e @n` for a player argument, but `/find @s`, `/pinfo @p` or `/send @a games` answered `No player named @s is online`. `@s`, `@p` and `@n` now mean the player who runs the command, `@r` a random online player, and `@a`/`@e` every online player: the argument's `all` choice where it has one (`/send @a games`), otherwise the command runs once per player.
- `/gban` and `/gmute` read a mistyped duration (`30minutes`, `0m`) as the start of the reason, and banned or muted for good: a word that starts with a digit but is not a duration is now refused with the right format.
- REST API: `POST /api/mutes` with a duration it could not read muted for good (it is now refused, like bans); `POST /api/maintenance` read anything but `true` as `false` (`"enabled": "yes"` lifted the maintenance) and an unreadable `delay` as no delay; a body that is valid JSON but not an object (`[]`, a bare word) was read as empty. All are now answered with `400` and what was expected.
- Beacon-PNX sent its health report from the moment it connected: when the proxy's challenge came late, the report reached the proxy before the hello and the link was refused ("say hello first"), then came back a few seconds later. Beacon-PNX now waits for the challenge, and the proxy ignores a health report that comes before the hello (as from an older Beacon-PNX, or while a pairing request waits for its operator).
- A scheduled task that the worker pool refused (Beacon stopping) ended its repetition for good, stuck as running, and a refused delayed task stayed listed: both are now handled.
- A background save that failed only reached the thread's default handler, outside Beacon's log: it is now logged with the store's name, and the next change saves again.
- Health checks no longer pile up when a check takes longer than the interval: one check at a time per server, so an old answer can no longer overwrite a newer one.
- Queue tips counted the players just sent and those gone in the place and size shown to the others.
- In-game command suggestions work again with Beacon in front. The client showed none at all, not even for PowerNukkitX's own commands (`/give ` now offers `@a @e @n @p @r @s` and the player names). The command list Beacon added to declared `/help`, which the client runs itself, and `/msg`, already an alias of PowerNukkitX's `/tell`. Either one made the client drop the whole list. Beacon now leaves the server's commands exactly as sent. It never declares `help` or `?`, nor a command whose name or alias the server already uses: such a command still runs through Beacon, with the server's syntax shown. In game, `/help` is the client's own help, which lists Beacon's commands too.
- The Beacon link port caps connections that have not proved the secret yet at 4 per address and 256 in all, and pairing requests at one per connection, 2 per address and 16 waiting: the port takes connections before any secret, so a script could hold thousands open or flood the console with requests. Linked servers do not count against the caps, so such a flood cannot keep them out. IPv6 sources count by /64, and a connection that neither proves the secret nor files a pairing request within 10 seconds is closed, whatever it sends; one with a pairing request still waiting is closed once the request expires (40 seconds at most).
- A plugin whose dependency failed to enable is no longer enabled against a missing plugin.
- Transfer tickets sent by cluster peers are capped (100,000) and checked, so a faulty peer cannot grow them without end.
- Each housekeeping cleanup runs on its own: one that failed no longer left the others' entries to pile up.
- `/ignore` could lose a name added at the same moment another change emptied the list.
- Saving accounts.json no longer holds the lock that logins and disconnects need for the whole file and its disk write; two saves at once never write into the same temporary file, and a failed write (full disk) leaves no temporary file behind.
- When Xbox Live cannot be reached to refresh its signing keys, logins keep using the keys already known for up to 24 hours instead of being refused; one refresh waits 5 s at most (it was 20 s per attempt, three attempts, with every login waiting).
- Shared data holds at most 10 000 keys; a plugin writing a new key per event can no longer grow it without end.
- What a server shows that the next one does not remove (player list entries, boss bars, scoreboard objectives) is remembered up to a limit, like entities already were.
- `/ignore` refuses names that cannot be player names and lists longer than 100 names.
- Data files (bans, accounts, mutes, maintenance, shared data, paired servers, config.yml from the setup wizard) are forced to disk before replacing the old file, so a power cut never leaves an empty one; `paired-servers.json` was not even replaced atomically. A rename blocked for a moment by an antivirus on Windows is retried.
- Saving maintenance and paired servers no longer runs on a network thread (a command's or the Beacon link's): it happens in the background, merged when several changes come at once, and is finished when the proxy stops.
- A database error on a working connection (a bad statement) no longer closes and reopens the connection as if it were lost.
- A player sent from a queue to a server that stopped answering (or while another move was running) lost their place and held a slot for 15 s: they now keep their place and the slot is freed.
- Shutdown: plugins are disabled while the database, the link and the shared data still work, and the scheduler stops (waiting up to 5 s for runs in progress) before the final saves, so no periodic save races them or touches a store already closed.
- Every fired event left its 10 s timeout timer queued, holding the event, until it expired: the timer is now cancelled when the event completes.
- A second Beacon started on a folder in use now prints one line and exits, instead of a Log4j error about `logs/latest.log` first.
- `DELETE /api/bans/{target}` could not lift a range ban such as `192.168.1.0/24` (the slash split the path).
- `/pinfo` showed the NetherNet signaling URL (`http://host:19132:19132`) as the joined address.
- Commands longer than 1024 characters are refused at the proxy instead of reaching the server.
- Beacon-PNX: the 2FA freeze never froze anyone on servers that give players their own UUID (offline
  mode): link messages name the network UUID, now resolved from the forwarding data.
- A switch refused with a translation key (`disconnectionScreen.notAllowed`) now gives a readable
  reason in chat and logs ("you are not whitelisted on this server").
- Server data relayed to players (commands, item lists) is no longer cut by the decoder's list limits.
- Fast switch: a server that refuses the player before taking them over (full, whitelist, ban, down) no
  longer sends them away through a reconnect, which could drop them off the network; they stay where they
  are and see why.
- Fast switch: a player leaving during a switch no longer leaves a ghost connection on the target server.
- Fast switch: rain and thunder of the previous server no longer stay on the client.
- Fast switch: the packets held during the dimension change are capped; a client stuck there falls back
  to a reconnect instead of using memory without limit.
- A server transferring a player to a host name no longer resolves it on the network thread.
- A failing step while stopping (database, NetherNet, plugin) no longer stops the rest of the shutdown or
  leaves the process hanging; plugins get `ProxyShutdownEvent` while the database and the API still work.
- Cluster: messages to other proxies are queued and written by each link's own thread; a stuck peer can
  no longer freeze a player's network thread. Lines from unauthenticated connections are capped while
  they are read.
- Beacon-PNX: messages to Beacon are queued and written by the link's thread; a stalled proxy can no
  longer freeze the PowerNukkitX main thread.
- Players could not join over NetherNet (Minecraft 1.26.70 GDK: "InitialConnection" error): the
  NetherNet pipeline handed raw data channel messages to a codec that only takes batches, so the
  first packet was misread and the connection dropped in silence. Beacon also asked NetherNet clients
  for the Bedrock encryption handshake, which they never do (DTLS already encrypts the link).
- A server that does not answer on its configured transport but does on the other one (recent
  PowerNukkitX builds only speak NetherNet) is reported with the `transport` setting to change.
- NetherNet joins that fail (untrusted identity token, refused offer, ICE or DTLS failure) are now logged;
  they were only visible at debug level, so a player who could not connect left no trace.
- Pairing refuses a server that announces Beacon's own port, which registered Beacon as its own backend.
- A paired server that comes back on another port has its address updated (and saved) instead of
  keeping the old one.
- NetherNet media now binds `nethernet.webrtc-port`; it used ephemeral UDP ports before, which no port
  forward covers.
- Fast switch: the client no longer floods its chat with "Duplicate entries" errors (armor trims) after
  a switch. Registries the client keeps for the whole session (trims, items, biomes, voxel shapes...)
  are sent once; a server sending a different one is reported, as it needs `transfer.mode: reconnect`.
- Fast switch took over ten seconds on recent clients: the dimension changes had no loading screen id,
  so the client never reported its loading screen closing and every change waited for the timeout.
  Switches now take about 400 ms.
- A dead player (death screen up) is no longer fast switched, which left them stuck on "Respawning";
  they reconnect instead. The proxy answers a client's respawn request only once per switch.
- Reconnects, fallbacks after a crash and switches of dead players failed for NetherNet players with
  "invalid IP address": their server address is the signaling URL (`http://host:port:port`), which was
  sent back as is.
- Dropped items and other packets carrying items could not be read once items come in an
  `ItemRegistryPacket` (protocol 2259), so their entity ids were not translated after a switch.
- The client's view distance was never read: its `RequestChunkRadiusPacket` was decoded as a server
  packet.
- Disconnect screens of recent clients print formatting codes as is ("§cYou are banned"): kick, ban and
  shutdown messages are sent without them.
- `/maintenance on <server>` is understood as `/maintenance <server> on` instead of failing with
  "<server> is not a delay".

[Unreleased]: https://github.com/AzaleeX/Beacon/compare/v0.0.1...dev
[0.0.1]: https://github.com/AzaleeX/Beacon/releases/tag/v0.0.1
