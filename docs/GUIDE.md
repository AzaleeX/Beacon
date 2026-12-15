<div align="center">
  <img src="../assets/icon.png" alt="Beacon icon" width="180">

  <h1>Beacon</h1>

  <p><strong>The modern Minecraft Bedrock proxy for PowerNukkitX networks.</strong></p>

  <p>
    One address for your players, multiple servers behind it.<br>
    A smoother, safer, easier-to-administer network.
  </p>

  <p>
    <img src="https://img.shields.io/badge/Minecraft-Bedrock-55C93D?style=flat-square" alt="Minecraft Bedrock">
    <img src="https://img.shields.io/badge/PowerNukkitX-compatible-4B8BBE?style=flat-square" alt="PowerNukkitX compatible">
    <img src="https://img.shields.io/badge/Java-25-orange?style=flat-square" alt="Java 25">
    <img src="https://img.shields.io/badge/status-development-yellow?style=flat-square" alt="Status development">
  </p>
</div>

---

## Why Beacon?

Beacon is a **Minecraft Bedrock Edition** proxy designed for **PowerNukkitX (PNX)**. It provides a
single entry point for your network and intelligently connects players to your lobbies, survival
servers, or minigames — without dropping them from the network when they switch servers.

Beyond a plain proxy, Beacon combines:

- **Smooth navigation** with `/server`, `/hub`, fast transfers and fallback servers.
- **Secure forwarding**: identity, XUID, UUID and the real address are forwarded with a signature
  verified by the Beacon-PNX plugin.
- **Two transports**: classic **RakNet** *and* **NetherNet** (WebRTC) — the transport Minecraft
  Bedrock 1.26.60+ (protocol 2225) is moving to — served from one listener, no extra configuration.
  Players can find the network through Beacon's own signaling, an **NXS** external signaling provider,
  or both; backend servers (BDS 1.26.60+) can be reached over NetherNet too.
- **Complete administration**: permissions, maintenance, firewall, bans, whitelist, 2FA, console.
- **Smart routing**: server groups, balancing by player count or latency, queues, auto-scaling.
- **Simple installation**: server pairing hands each PNX server its forwarding secret automatically.
- **High-performance architecture**: lightweight network relay, native transports, and readiness for
  the evolution of the Bedrock protocol.
- **Extensibility**: Java API for proxy-side plugins.

> **Current version:** `1.0.0-SNAPSHOT` · **Java 25** · Bedrock **1.26.50 – 1.26.70** ·
> PowerNukkitX **3.0.8**

| Feature | What Beacon provides |
|---|---|
| Proxy network | One public address for multiple PNX servers |
| Transports | RakNet **and** NetherNet (WebRTC) side by side on the listener port, NXS signaling, NetherNet backends |
| Routing | Lobbies, groups, fallback, and selection by load or latency |
| Transfers | Change servers without leaving the network (fast or reconnect) |
| Security | Signed forwarding, Xbox Live, firewall, IP/CIDR bans, anti-bot |
| Administration | Network commands, permissions, maintenance, config reloads |
| PNX integration | Companion plugin to protect and enhance every backend server |
| Extensibility | Java API for developing proxy-side plugins |
| Observability | Health checks, latency, server status, REST + WebSocket + Prometheus |

---

## Table of contents

1. [How it works](#1-how-it-works)
2. [What is in the project](#2-what-is-in-the-project)
3. [Prerequisites](#3-prerequisites)
4. [Building](#4-building)
5. [Quick start (5 minutes)](#5-quick-start-5-minutes)
6. [Manual installation (test network on your PC)](#6-manual-installation-test-network-on-your-pc)
7. [NetherNet (WebRTC) transport](#7-nethernet-webrtc-transport)
8. [Beacon configuration (`config.yml`)](#8-beacon-configuration-configyml)
9. [Beacon-PNX configuration](#9-beacon-pnx-configuration)
10. [Commands and permissions](#10-commands-and-permissions)
11. [Network features](#11-network-features)
12. [Production deployment](#12-production-deployment)
13. [Writing a Beacon plugin](#13-writing-a-beacon-plugin)
14. [Troubleshooting](#14-troubleshooting)
15. [Known limitations](#15-known-limitations)
16. [Roadmap](#16-roadmap)
17. [For developers](#17-for-developers)

---

## 1. How it works

```
                         ┌──────────────► PNX "lobby"    (127.0.0.1:19133)
 Player ──► Beacon ──────┤
  (19132)   (proxy)      └──────────────► PNX "survival" (127.0.0.1:19134)
```

1. **The player connects to Beacon** (port 19132 by default, over RakNet or NetherNet). Beacon
   verifies their Xbox Live account, encrypts the connection, and selects a server (the first entry
   of the `try` list that answers).
2. **Beacon connects to the PNX server on the player's behalf.** It forwards the player's identity
   (username, XUID, UUID, real IP) **signed with a shared secret**. The **Beacon-PNX plugin**,
   installed on every PNX server, verifies that signature: nobody can join your servers by bypassing
   the proxy, and nobody can impersonate another player.
3. **Beacon then relays traffic** in both directions. It reads only the few packets it needs
   (connection, proxy commands, kick, transfer) and forwards everything else untouched, without
   decoding it. Result: low CPU usage, no added latency, and a minor Minecraft update almost never
   breaks the proxy.
4. **Server changes** (`/server survival`): Beacon sends the player back to Beacon's own address
   (a 1–2 second loading screen) with a *ticket* that says which server to send them to. The player
   never sees the PNX server addresses.
5. **If a server crashes or kicks the player**, Beacon sends them to a fallback server instead of
   disconnecting them, with a message explaining why.

---

## 2. What is in the project

| Module | Artifact | Role |
|---|---|---|
| `beacon-proxy` | `beacon-proxy/build/libs/Beacon.jar` | **The proxy**, executable (`java -jar`). |
| `beacon-pnx` | `beacon-pnx/build/libs/Beacon-PNX.jar` | **PNX plugin** to drop into the `plugins/` folder of **each** PNX server. |
| `beacon-api` | `beacon-api/build/libs/beacon-api-1.0.0-SNAPSHOT.jar` | API to write **Beacon** plugins (proxy side). |
| `beacon-forwarding` | (bundled in both jars above) | Signed forwarding format for the identity exchanged between Beacon and Beacon-PNX. |

The empty `src/` folder at the root is a leftover of the first version of the project; you can delete it.

---

## 3. Prerequisites

- **Java 25** (for example [Eclipse Temurin 25](https://adoptium.net/)). Check with `java -version`.
  Beacon and PNX 3.0.8 can run on separate Java installs.
- **PowerNukkitX 3.0.8** (the *shaded* jar, the one launched with `java -jar`).
- **Minecraft Bedrock** in a version accepted by your PNX (up to 1.26.70, protocol 2259, for PNX 3.0.8). For NetherNet,
  **1.26.60+ clients** are the ones that speak it.
- **Internet access on the Beacon machine** when `online-mode: true` (Xbox Live account verification).
- About **1 GB of RAM per PNX server** and **256 MB for Beacon** for testing.

---

## 4. Building

From the project root:

```bash
# Windows (PowerShell or cmd)
gradlew.bat build

# Linux / macOS / Git Bash
./gradlew build
```

The command builds everything and runs the automated tests. Outputs:

- `beacon-proxy/build/libs/Beacon.jar`
- `beacon-pnx/build/libs/Beacon-PNX.jar`

To build without running tests: `gradlew.bat build -x test`.

### Versions, changelog and releases

**Versioning.** Beacon follows [Semantic Versioning](https://semver.org): `MAJOR.MINOR.PATCH`, with
`-alpha.N`, `-beta.N` or `-rc.N` for pre-releases. The version lives in one place,
`beaconVersion` in `gradle.properties`:

| Build | Version | Example |
|---|---|---|
| Local (`gradlew build`) | `<version>-SNAPSHOT` | `1.1.0-SNAPSHOT` |
| Nightly (every push to `dev`) | `<version>-dev.<commits since tag>+<commit>` | `1.1.0-dev.14+a1b2c3d` |
| Release (`-Prelease`, tag `v<version>`) | `<version>` | `1.1.0` |

`java -jar Beacon.jar --version` prints the version and what the build supports.

**Changelog.** Every change goes under `## [Unreleased]` in [`CHANGELOG.md`](../CHANGELOG.md)
([Keep a Changelog](https://keepachangelog.com) format), in `Added`, `Changed`, `Deprecated`, `Removed`,
`Fixed`, `Security`, or `Upgrade notes` for what operators must do by hand.

**Cutting a release**, either way:

- On GitHub: **Actions → Prepare release → Run workflow**, pick `patch` / `minor` / `major` (or
  `release` to finalize a pre-release) and optionally a pre-release label. It moves [Unreleased] to the
  new version's entry, updates `gradle.properties`, builds and tests, commits and tags as you, and
  drafts the release.
- Locally:

  ```bash
  python .github/scripts/release.py next minor        # shows the version it will be
  python .github/scripts/release.py prepare minor     # edits CHANGELOG.md and gradle.properties
  git commit -am "chore(release): v1.1.0"
  git tag -a v1.1.0 -m "Beacon 1.1.0"
  git push --follow-tags
  ```

**What the workflows do** (`.github/workflows/`):

- **CI** (`ci.yml`, every push and pull request): Gradle wrapper validation, the release tooling's own
  tests, compile, every test, the jars as workflow artifacts (test reports when something fails).
- **Release** (`release.yml`, on a `v*` tag): refuses a tag that disagrees with `gradle.properties`
  or has no dated CHANGELOG entry, builds and tests, checks the jar reports the right version, then
  creates a **draft** GitHub release: compatibility table read from the jar, changes grouped by
  section, upgrade notes, downloads with sizes and SHA-256, compare link. Review it, then publish.
- **Nightly** (`nightly.yml`, every push to `dev`): refreshes a single `nightly` pre-release with
  the [Unreleased] notes and the commits since the last release. The release is edited in place and
  its `nightly` tag moved to the new commit: neither is deleted, so its link and download counts stay.
  To leave the tag where it is, set the repository variable `NIGHTLY_MOVE_TAG` to `false`, or untick
  *Move the nightly tag* when running the workflow by hand: only the files and notes are refreshed.

---

## 5. Quick start (5 minutes)

This is the fastest way to hook a PowerNukkitX server to Beacon: the server **pairs** itself and
receives its forwarding secret automatically. No secret copying, no editing of two configs.

### 5.1 Start Beacon

```bash
beacon/
├── Beacon.jar
├── start.sh       # Linux / macOS   (both scripts come with every release)
└── start.bat      # Windows
```

```bash
cd beacon
./start.sh          # or start.bat, or: java -jar Beacon.jar
```

The scripts check that Java 25 is installed and say where to get it, and set the memory
(`BEACON_MEMORY=2G ./start.sh` for more). `java -jar Beacon.jar --help` lists the options.

On the first start an interactive **setup wizard** asks for the essentials in six short steps
(network, servers, security, storage, REST API, review) and writes a commented `config.yml`:

- each server's address is pinged, and its transport (RakNet or NetherNet) is picked from the answer;
- every answer is checked (names, `host:port`, a server on the proxy's own port...);
- `<` goes back a step, `?` explains a question, `q` quits without writing anything;
- the review lets you change any step before the file is written; a replaced config is kept as
  `config.yml.bak`.

Run it again later with `--setup`. Without a terminal (a service, Docker without `-it`) it is skipped and
the default config is used. Beacon also creates a **random `forwarding.secret`**, `plugins/`
and `logs/`. Its console shows the listener, RakNet and NetherNet both.

> Prefer Docker? `docker compose up -d` from the repository, see [section 12](#12-production-deployment).

> Pairing is on by default (`pairing.auto-accept-local: true`): a server on the **same machine** is
> accepted automatically. For a server on another machine, see step 5.3.

### 5.2 Drop the plugin into your PNX server

Copy `Beacon-PNX.jar` into the server's `plugins/` folder and start the server **once** so it
creates `plugins/Beacon-PNX/config.yml`. Leave the placeholder there:

```yaml
# plugins/Beacon-PNX/config.yml
secret: "paste-the-secret-from-beacon-config-yml"   # leave as is: this triggers pairing
pairing: true
link:
  address: "127.0.0.1:19300"   # Beacon's link address (only if not on the same machine)
```

On startup, the plugin sends a **pairing request** to Beacon instead of complaining about the secret.

### 5.3 Pairing — automatic or with one console command

- **Server on the same machine as Beacon:** accepted instantly. The plugin console shows:

  ```
  [Beacon-PNX]: Saved the secret the proxy gave this server; it is linked as 'lobby'
  ```

  Beacon registers the server automatically (under the `server-name` you set, or `server-<port>`),
  remembers it in `paired-servers.json`, and it survives restarts and config reloads — you never have
  to edit `servers:` in `config.yml`.

- **Server on another machine (or when auto-accept is off):** the request waits for you. The Beacon
  console shows:

  ```
  Pairing request from 203.0.113.7:19133 (PowerNukkitX): decide with 'pair accept 3f2a' or 'pair deny 3f2a'; it expires in 30 seconds
  ```

  Then, within 30 seconds:

  ```
  pair accept 3f2a     # sends the secret to the server and registers it
  pair deny 3f2a       # refuses it; the plugin stays quiet until that server restarts
  ```

  `pair` (without arguments) lists the pending requests. The pairing request is authenticated by the
  plugin's challenge/nonce, and any unrecognized remote host can never silently join your network:
  the forwarded identity is still signed, verified by every Beacon-PNX server.

### 5.4 Connect

Distribute Beacon's address to players (`host:19132`). That's it — servers join and leave the network
with paired secrets, and stay registered across restarts.

> Later, if you prefer managing secrets by hand, set `forwarding.secret` in Beacon and the same value
> in each plugin's config, and set `pairing: false` in Beacon-PNX. Everything else stays the same.

---

## 6. Manual installation (test network on your PC)

We will set up: **Beacon** on port **19132**, a PNX **lobby** on **19133** and a PNX **survival** on
**19134**, all on the same machine.

### 6.1 Recommended layout

```
test-network/
├── beacon/
│   └── Beacon.jar
├── lobby/
│   ├── pnx.jar
│   └── plugins/Beacon-PNX.jar
└── survival/
    ├── pnx.jar
    └── plugins/Beacon-PNX.jar
```

### 6.2 First Beacon startup

```bash
cd test-network/beacon
java -jar Beacon.jar
```

On first startup, Beacon creates `config.yml` (with a **random secret**), `plugins/` and
`logs/latest.log`. You should see a line like:

```
[INFO]: Beacon is listening on 0.0.0.0:19132 (Bedrock 1.26.70 / protocol 2259, nio transport, ...)
```

Stop it with `end` (or Ctrl+C), then edit `beacon/config.yml`:

```yaml
servers:
  lobby:
    address: "127.0.0.1:19133"
  survival:
    address: "127.0.0.1:19134"

try:
  - lobby

permissions:
  operators: [YourName]   # Xbox username (or XUID): all proxy commands
```

Note the value of `forwarding.secret`: you will need it next.

### 6.3 Prepare each PNX server

For **lobby** and then **survival**:

1. Start PNX once so it generates its files, **with the `--add-opens` flags** (required; see note):

   ```bash
   cd test-network/lobby
   java --add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.io=ALL-UNNAMED -jar pnx.jar
   ```

   Stop it (`stop`).

2. Edit `pnx.yml` and set the **port** of the server: `19133` for lobby, `19134` for survival.
   ⚠️ the port in `pnx.yml` takes precedence over `--port` on the command line.

3. Edit `plugins/Beacon-PNX/config.yml` (created on first startup with the plugin) and paste the
   **same secret** as in Beacon's `config.yml`:

   ```yaml
   secret: "the-secret-copied-from-beacon/config.yml"
   ```

4. Restart PNX. In its console you should see:

   ```
   [Beacon-PNX]: Accepting players from Beacon only
   ```

> **Why `--add-opens`?** Without these flags, PNX on Java 25 cannot load some plugins
> (`InaccessibleObjectException`). This is not specific to Beacon-PNX: PNX's official startup script
> uses the same flags.

### 6.4 Start the network

Start the PNX servers first, then Beacon (Beacon tolerates the other order too: it re-checks server
status every 10 seconds).

```bash
# Terminal 1
cd test-network/lobby    && java --add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.io=ALL-UNNAMED -jar pnx.jar
# Terminal 2
cd test-network/survival && java --add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.io=ALL-UNNAMED -jar pnx.jar
# Terminal 3
cd test-network/beacon   && java -jar Beacon.jar
```

In the Beacon console, after a few seconds:

```
[INFO]: Server lobby is online (3 ms)
[INFO]: Server survival is online (3 ms)
```

### 6.5 Connect with Minecraft

In Minecraft: **Join → Servers → Add server**, address `127.0.0.1`, port `19132`.

- If you join from **another device** (phone, console) on the same network, use the PC's local IP
  (e.g. `192.168.1.20`) and allow Java through Windows Firewall (UDP 19132).
- If the game installed on the **same PC** cannot join `127.0.0.1` (old Microsoft Store/UWP builds),
  run once as administrator:
  `CheckNetIsolation.exe LoopbackExempt -a -n="Microsoft.MinecraftUWP_8wekyb3d8bbwe"`

---

## 7. NetherNet (WebRTC) transport

Since Bedrock **1.26.60** (protocol 2225), the retail client can reach servers without RakNet, using
**NetherNet** — Microsoft's WebRTC-based transport, what Minecraft console and the Xbox client already
use. Beacon serves **both transports from the same listener**, so players on every game version can
join the same address:

| | RakNet | NetherNet |
|---|---|---|
| Clients | Bedrock ≤ 1.26.60 | Bedrock 1.26.60+ |
| Audience | every Bedrock client | retail client (phone/console/PC Store) |
| Transport | UDP + RakNet reliability | WebRTC (ICE/DTLS/SCTP) over UDP, HTTP or HTTPS signaling over TCP |

### 7.1 How it fits one listener

- **Signaling (TCP)** rides the listener port itself as HTTP(S): one port forward serves RakNet UDP
  *and* NetherNet TCP signaling. When RakNet holds the UDP side of 19132, NetherNet's signaling simply
  uses the TCP side.
- **Media (UDP)** — WebRTC peer connections (`webrtc-port`, default **19136**) — is a separate UDP
  port shared by every player's media.
- The exact Bedrock pipeline (framing, compression, batching) is installed on both transports, so
  sessions, commands, transfers and fallback behave identically whichever way the player came in.

```
              UDP 19132 ──► RakNet listeners
Players ────► TCP 19132 ──► NetherNet HTTP(S) signaling
              UDP 19136 ──► WebRTC media (ICE/DTLS)
```

### 7.2 What to forward (hosting)

| Protocol | Default port | Purpose |
|---|---|---|
| UDP | 19132 | RakNet listener |
| TCP | 19132 | NetherNet HTTP(S) signaling |
| UDP | 19136 | NetherNet WebRTC media |

### 7.3 Identity and trust

On first start, Beacon generates `nethernet-identity.pem` (an operator identity key) and signs every
join token with it. Players **pin that identity**: keep the file — if it changes, every player sees
the trust prompt again. The `nethernet.identity-domain` key names the certificate's SAN and can help
match your site (e.g. point it at the domain players type into the server list, e.g.
`identity-domain: "yourdomain.io"` + `advertise-addresses: ["yourdomain.io:19136"]`) so the client
treats your network like an official one.

### 7.4 TLS signaling (recommended in production)

Retail clients refuse plaintext HTTP signaling after some grace; serving it over TLS avoids warnings
and mixed behavior. Set `tls.certificate` / `tls.key` (PEM, relative to Beacon's folder, e.g.
Let's Encrypt's `fullchain.pem`/`privkey.pem`) in the `nethernet` section; `tls.password` only for
encrypted keys. With TLS enabled the listener serves `https` and `http`.

### 7.5 NAT traversal

- `advertise-addresses`: the public addresses announced to joining players, e.g.
  `["play.example.com:19136"]`. Usually set to the domain forward to the proxy. When it is empty and
  the listener is bound to one address (not `0.0.0.0`), only that address is announced, so clients do
  not waste checks on container or VPN interfaces.
- `stun-servers`: e.g. `["stun:stun.l.google.com:19302"]` lets the machine discover its public address
  when `advertise-addresses` is empty; ignored when it is not.
- `ice-servers`: TURN servers for strict NATs (`turn:user:pass@turn.example.com:3478`).
- `trusted-proxies`: reverse proxies (nginx, an HTTP load balancer…) in front of the signaling port,
  as addresses or CIDR ranges. Their `X-Forwarded-For` header is trusted for the player's address and
  the per-address limit does not apply to them. List every proxy of a chain.

Media always uses `webrtc-port`: Beacon binds every peer's ICE/DTLS traffic to that one UDP port, so a
single port forward is enough (no ephemeral ports to open).

### 7.6 Signaling modes: built-in, NXS, hybrid

`nethernet.signaling-mode` decides how NetherNet players find the network:

| Mode | What happens | Ports to open |
|---|---|---|
| `builtin` (default) | Beacon serves the HTTP(S) signaling endpoint on `nethernet.port`. | TCP 19132 + UDP 19136 |
| `nxs` | Beacon registers with an **NXS** (NetherNet eXternal Signaling) provider. The provider lists the network, checks players in and sends them straight to `webrtc-port` with an admission ticket. Nothing listens on the TCP port. | UDP 19136 |
| `hybrid` | Both: players arrive either way. If the provider is unreachable, built-in signaling keeps working. | TCP 19132 + UDP 19136 |

```yaml
nethernet:
  signaling-mode: nxs
  nxs:
    token: "file:secrets/nxs-token"   # or the token itself; empty registers anonymously
    endpoint: "https://agent.warden.cloud"
    assisted-joins: false             # let the provider help players behind a NAT without port forward
    connection-checks: true           # let the provider check from several regions that 19136 is reachable
    location: { country: "FR", city: "Paris" }   # empty: estimated by the provider
    deregister-on-shutdown: false     # true for containers whose data folder does not survive
```

- The registration is kept in `nethernet/provider-state/`. **Keep that folder**: without it every start
  registers a new network at the provider.
- The provider may hand you a link (for example to claim the network in its dashboard). It grants
  access, so Beacon writes it to `nethernet/operator-link.txt` (owner-only on Linux) instead of the log.
- Beacon reports the same MOTD, player counts and maintenance state as the RakNet ping, the Bedrock
  protocols it accepts, and, for every admitted player, whether the join ended in game or was refused.
  No player name or disconnect text is sent.
- In `nxs` mode a failed registration stops NetherNet (RakNet keeps running); in `hybrid` it is logged and
  built-in signaling carries on.

### 7.7 NetherNet-specific options

| Key | Default | Description |
|---|---|---|
| `nethernet.enabled` | `true` | Start the NetherNet transport next to RakNet. |
| `nethernet.port` | `19132` | TCP port of the HTTP(S) signaling endpoint. |
| `nethernet.webrtc-port` | `19136` | UDP port shared by every WebRTC peer's media. Cannot be the listener port. |
| `nethernet.signaling-mode` | `builtin` | `builtin`, `nxs` or `hybrid` (see 7.6). |
| `nethernet.trusted-proxies` | `[]` | Reverse proxies whose `X-Forwarded-For` is trusted (see 7.5). |
| `nethernet.nxs.*` | | NXS provider registration (see 7.6). |
| `nethernet.max-connections-per-address` | `8` | Signaling connections one address may hold (players behind one NAT share it — raise it for households/LAN parties). |
| `nethernet.max-pending-joins` | `64` | How many joins may wait for a WebRTC answer at once. |
| `nethernet.identity-domain` | `"beacon"` | SAN of the identity key; see 7.3. |

The listener mirrors the same dynamic MOTD (`{online}`, `{max}`) from RakNet's ping data to NetherNet,
so the server list is identical for clients on either transport.

### 7.8 NetherNet backend servers

Beacon can also **connect to a backend over NetherNet**, for Bedrock Dedicated Server 1.26.60+ or any
software serving NetherNet signaling. The address is then the server's signaling port (TCP):

```yaml
servers:
  bds:
    address: "127.0.0.1:19140"
    transport: nethernet
```

- Each connection presents an identity carrying the same key as the forged login, as BDS refuses a
  login whose key the connection does not present. Run the backend in offline mode behind Beacon.
- Health checks probe the signaling endpoint (HTTPS, then HTTP). Vanilla BDS sends no status, so its
  player counts show as unknown.
- No Bedrock encryption is negotiated: DTLS already encrypts the link.
- PowerNukkitX 3.0.8 also serves NetherNet signaling on its own port, so `transport: nethernet` can point
  at it; RakNet stays the tested, recommended link between Beacon and PNX. PNX's media port is ephemeral
  unless `network-settings.nethernet.udpPort` is set, so it does not collide with Beacon's `webrtc-port`
  on the same machine — if you set it, pick another port than 19136.

---

## 8. Beacon configuration (`config.yml`)

The file ships fully commented; this section covers the essentials. When something is wrong, Beacon
lists **every** error at startup and refuses to start — rather than running with a half-broken config.

| Key | Default | Description |
|---|---|---|
| `listener.host` / `port` | `0.0.0.0` / `19132` | Address and port the players connect to (RakNet + signaling). |
| `listener.motd` / `sub-motd` | | Text shown in the server list. |
| `listener.max-players` | `500` | Max players on the whole network (`beacon.bypass.full` bypasses). |
| `online-mode` | `true` | Verifies Xbox Live accounts. **Leave `true`** in production. |
| `encryption` | `true` | Encrypts the player ↔ proxy connection. |
| `compression` | `zlib` | `zlib` or `snappy` between players and proxy. |
| `servers.<name>.address` | | `ip:port` of the PNX server. |
| `servers.<name>.restricted` | `false` | When `true`, the `beacon.server.<name>` permission is needed to reach it. |
| `servers.<name>.transport` | `raknet` | `raknet`, or `nethernet` for a Bedrock Dedicated Server 1.26.60+ reached over WebRTC (see 7.8). |
| `try` | `[lobby]` | Servers tried in order at connection (offline ones are skipped). |
| `fallback.enabled` / `servers` | `true` / `[]` | Where a kicked player or one whose server went down is sent (empty = `try` list). |
| `forced-hosts` | `{}` | Send to a server depending on the address used, e.g. `"survival.example.com": survival`. |
| `forwarding.mode` | `beacon` | `beacon` (signed, recommended), `waterdog` (WaterdogPE-compatible claims, unsigned), `none`. |
| `forwarding.secret` | random | Secret shared with Beacon-PNX. **Never publish it.** |
| `forwarding.waterdog-claims` | `true` | Also adds `Waterdog_IP` / `Waterdog_XUID` claims for plugins that read them. |
| `transfer.public-address` | `""` | Address used when switching servers. Empty = the address the player joined with. |
| `transfer.ticket-lifetime` | `30` | Seconds a pending server switch stays valid. |
| `nethernet.*` | see section 7.7 | The NetherNet (WebRTC) transport. |
| `pairing.auto-accept-local` | `true` | Automatic pairing of Beacon-PNX servers on this machine. |
| `database.*` | `none` | Store accounts and bans in SQLite or MySQL instead of `accounts.json` and `firewall.json` (see 8.1). |
| `motds.<group or host>.motd` / `.sub-motd` | | A server-list entry for one group or forced host, shown to NetherNet players that name it (see 8.2). |
| `network.threads` | `0` | Network threads (0 = 2 × CPU cores). |
| `network.native-transport` | `true` | epoll (Linux) / kqueue (macOS) when available. |
| `network.connect-timeout` | `5000` | ms waiting for a PNX server to answer. |
| `network.login-timeout` | `30` | Seconds max to finish the connection. |
| `network.accept-older-protocols` | `true` | Allows game versions other than Beacon's maximum. |
| `network.proxy-protocol` | `false` | Enable behind a load balancer speaking the PROXY protocol. |
| `network.packet-limit` | `8000` | RakNet packets per second per IP. |
| `security.max-connections-per-ip` | `5` | Max simultaneous connections per IP (0 = unlimited). |
| `security.logins-per-minute` | `20` | Connection attempts per IP per minute (0 = unlimited). |
| `security.max-pending-logins` | `200` | Connections still logging in, all addresses together; past it new ones are refused until some finish (0 = unlimited). |
| `health-check.enabled` / `interval` / `timeout` | `true` / `10` s / `2000` ms | Regular ping of the PNX servers. |
| `permissions.operators` | `[]` | Usernames or XUIDs with all permissions. |
| `permissions.default` | server, hub | Permissions every player has. |
| `messages.*` | | Every text sent to players (`§` color codes). |

**`reload`** applies immediately: servers, routing (`try`, fallback, forced-hosts), forwarding,
messages and permissions. **Restart required** for: `listener`, `nethernet`, `network`, `security`,
`online-mode`, `encryption`, `compression`.

---

## 9. Beacon-PNX configuration

`plugins/Beacon-PNX/config.yml` on **each** PNX server.

| Key | Default | Description |
|---|---|---|
| `secret` | placeholder | **Exactly** Beacon's `forwarding.secret`. Leave the placeholder to use pairing instead. |
| `pairing` | `true` | With no secret set, ask the proxy for one at startup (see section 5). |
| `require-forwarding` | `true` | Rejects connections that did not come through Beacon. **Leave `true`.** |
| `max-age` | `30` | Validity (seconds) of a signed login. Keep clocks synced (NTP). |
| `override-player-address` | `true` | `Player#getAddress` returns the player's real IP (IP bans, logs, plugins). Side effect: `Player#getPing` returns `-1`. |
| `kick-message` | | Message for players that try to connect directly. |
| `hide-switch-messages` | `true` | No "joined/left the game" when a player only switches servers inside the network. |
| `link.enabled` | `true` | Direct connection with Beacon (health, messages, data, commands). |
| `link.address` | `127.0.0.1:19300` | Address of Beacon's `link` port. The link has a heartbeat: silent for 20 s, it is dropped and opened again. |
| `link.server-name` | `""` | Name of this server in Beacon; empty = found from the port. |

> There is nothing to change about `xbox-auth` in `pnx.yml`: Beacon-PNX handles accepting connections
> coming from the proxy, and it is Beacon that verifies Xbox Live accounts.

PNX IP bans (`ban-ip`) match the player's **real** IP.

**For PNX plugin developers**: `BeaconPnxPlugin.getForwardingData(player)` gives the data forwarded
by the proxy (username, XUID, UUID, real IP, port); `BeaconPnxPlugin.getPreviousServer(player)` the
server the player came from when they switched, and `hasSwitchedIn(player)` whether they switched.

`/beaconpnx` (permission `beacon.pnx.status`, ops by default) shows the forwarding and link state;
`/beaconpnx player <name>` shows what Beacon forwarded about a player.

---

## 10. Commands and permissions

In game, type with `/`; in Beacon's console, without. The Beacon commands look like normal ones:
suggestions as you type `/`, descriptions, arguments, and the server list proposed by `/server` and
`/send`. Every player sees only the commands they may use; an unknown command (or one the player may
not use) is forwarded to the PNX server. Plugin commands appear too, with arguments derived from
their `usage()` (`<required>`, `[optional]`; an argument named `server` proposes the servers, a
`player` argument proposes the players).

- **Selectors** work in player arguments, as the client proposes them: `@s`, `@p` and `@n` are you,
  `@r` a random online player, `@a` and `@e` every online player (`/send @a games` sends everyone;
  a command without an `all` choice runs once per player).
- In game, **`/help`** is the client's own help: it lists Beacon's commands with the server's. Beacon's
  `help` command is for the console and the REST API.
- A Beacon command whose name or alias the server already uses (`/msg`, an alias of PowerNukkitX's
  `/tell`; a plugin's `/banlist`) still runs through Beacon, but the client shows the server's syntax
  for it: Beacon never declares a label twice, which would make the client drop every suggestion.
- A duration that starts with a digit but is not one (`30minutes`) is refused by `/gban` and `/gmute`,
  rather than read as the start of the reason (which used to ban or mute for good).

| Command | Permission | Effect |
|---|---|---|
| `/server [name]` | `beacon.command.server` *(all)* | List the servers or send yourself to one. |
| `/hub`, `/lobby` | `beacon.command.hub` *(all)* | Return to the lobby. |
| `/glist [server]` | `beacon.command.glist` | Players per server, or on one server. |
| `/find <player>` | `beacon.command.find` | Which server a player is on. |
| `/send <player\|all\|current> <server>` | `beacon.command.send` | Move players. |
| `/gkick <player> [reason]` | `beacon.command.kick` | Disconnect a player from the network. |
| `/alert <message>` | `beacon.command.alert` | Message to all players. |
| `/servers` | `beacon.command.servers` | Status and latency of the servers. |
| `/reload` | `beacon.command.reload` | Reload `config.yml`. |
| `/beacon` | `beacon.command.info` | Version and status of the proxy. |
| `/restart [reason]`, `/grestart` | `beacon.command.restart` | Restart the **whole** proxy (see below). |
| `/end` | `beacon.command.end` | Stop the proxy. |
| `/maintenance ...` | `beacon.command.maintenance` | Maintenance of the network or a server (section 11). |
| `/gban <target> [duration] [reason]` | `beacon.command.ban` | Ban a player, an IP, or a range from the network. |
| `/gunban <target>` | `beacon.command.ban` | Lift a ban. |
| `/banlist [page]` | `beacon.command.ban` | List bans. |
| `/firewall [status\|allow\|disallow\|check\|geo\|attack]` | `beacon.command.firewall` | Firewall status, allowlist, IPs, countries/ASNs, attack mode. |
| `/queue [leave]` | `beacon.command.queue` | Queue for a full server and status. |
| `/2fa [code\|setup\|confirm\|disable]` | *(all)* | Two-factor authentication for your account. |
| `/2fa reset <player>` | `beacon.command.2fa.reset` | Remove 2FA from a player who lost their phone. |
| `/seen <player>` | `beacon.command.seen` | Player record (first/last visit, play time, old usernames). |
| `/gwhitelist [on\|off\|add\|remove\|list]` | `beacon.command.whitelist` | Network whitelist. |
| `/sendcmd <server\|all> <command>` | `beacon.command.sendcmd` | Run a command in a linked server's console. |
| `/scale [group] [up\|down]` | `beacon.command.scale` | Auto-scaling status; start/stop a server. |
| `/proxies` | `beacon.command.proxies` | The proxies of the cluster. |
| `/msg <player> <message>` (`/tell`, `/w`) | *(all)* | Private message to a player, whatever their server. |
| `/r <message>` (`/reply`) | *(all)* | Reply to the last private message. |
| `/staffchat <message>` (`/sc`) | `beacon.command.staffchat` | Staff channel, shared by the whole network and the console. |
| `/ignore <player\|list>` | *(all)* | Ignore (or stop ignoring) a player's private messages. |
| `/msgtoggle` | *(all)* | Refuse or accept private messages. |
| `/socialspy` (`/spy`) | `beacon.command.socialspy` | See every private message of the network. |
| `/gmute <player> [duration\|perm] [reason]` | `beacon.command.mute` | Mute a player on the whole network. |
| `/gunmute <player>`, `/mutelist` | `beacon.command.mute` | Lift a mute, list mutes. |
| `/ping [player]` | *(all)* | Latency of you or a player. |
| `/uptime` | *(all)* | How long Beacon has been running. |
| `/goto <player>` | `beacon.command.goto` | Go to the server of a player. |
| `/pull <player>` | `beacon.command.send` | Bring a player to your server. |
| `/pinfo <player>` | `beacon.command.pinfo` | Server, ping, address, device, version, XUID, mute of a player. |
| `/kickall [server] [reason]` | `beacon.command.kick` | Kick everyone (or a server's players) but you and `beacon.kickall.exempt`. |
| `/clearchat [server]` | `beacon.command.clearchat` | Clear the chat of everyone. |
| `/alerttitle <title> [\| subtitle]` | `beacon.command.alert` | Title on every screen. |
| `/help` | `beacon.command.help` | List available commands. |
| `pair [accept <id>\|deny <id>]` *(console)* | console only | See and answer server pairing requests. |

Other permissions: `beacon.bypass.full` (join when the network is full), `beacon.server.<name>`
(access to a `restricted` server), `beacon.maintenance.bypass` (never affected by maintenance),
`beacon.queue.bypass` (never queued), `beacon.whitelist.bypass`, `beacon.antibot.bypass`,
`beacon.command.seen.address` (see the IP in `/seen`), `beacon.chat.bypass` (no anti-spam, rate limit
or switch cooldown; blocked words are still masked), `beacon.kickall.exempt`.

**Permission groups** (for VIPs, staff…):

```yaml
permissions:
  operators: [YourName]           # all permissions
  default: [beacon.command.server, beacon.command.hub, beacon.command.queue]
  groups:
    vip:
      permissions: [beacon.priority.vip]
      players: [Steve, "2535412345678901"]   # usernames or XUID
    staff:
      permissions: [beacon.command.*, beacon.maintenance.bypass, beacon.2fa.required]
      players: [Alex]
```

### `/restart`: full restart

`/restart` shuts the whole proxy down and starts it **again fresh in the same process**, so you never
have to retype `java -jar`:

1. Beacon first reads `config.yml`. If it contains an error, **the restart is cancelled** (the errors
   are printed) and the proxy keeps running normally.
2. Players are disconnected with `messages.restarting` ("The proxy is restarting. Join again in a few
   seconds.").
3. Everything shuts down and starts again: listeners, threads, plugins.
4. The new proxy reads the **whole** config, including what `reload` cannot apply (port, `network`,
   `security`, `online-mode`…), and **reloads plugins from their jars** (you can hence replace a plugin
   then do `/restart`).

The restart takes under a second; players reconnect immediately. To update `Beacon.jar` itself you
must `end` and restart the process.

---

## 11. Network features

Everything is configured in `config.yml`. When your `config.yml` predates a new option, Beacon
**adds by itself** the new sections (with their comments) at startup and keeps the old file in
`config.yml.bak`. Nothing you wrote is modified.

### Smart routing: server groups

A **group** is a set of servers that do the same thing (several lobbies, several minigames). A group
name is accepted anywhere a server name is: `try`, `fallback.servers`, `forced-hosts`, `/server`,
`/send`.

```yaml
groups:
  lobbies: [lobby1, lobby2, lobby3]
routing:
  strategy: least-players   # least-players | lowest-latency | random | first
  skip-full: true           # avoid full servers (unless all are full)
try: [lobbies]
```

| Strategy | The player goes to… |
|---|---|
| `least-players` | the group server with the fewest players (spreads the load) |
| `lowest-latency` | the one that answered the last health check fastest |
| `random` | any of them |
| `first` | the first online in the list |

Offline servers are always skipped. `/server lobbies` sends to the best lobby, `/send all lobbies`
spreads everyone.

### Smart maintenance

```
/maintenance                      current status
/maintenance on                   whole network, immediately
/maintenance on 5m                whole network, after a 5 minute countdown
/maintenance off
/maintenance survival on 2m       a single server
/maintenance survival off
/maintenance cancel [server]      cancels a countdown
```

- **Network**: players receive the countdown in chat (5m, 2m, 1m, 30s, 10s, 5…1), then are
  disconnected with `messages.maintenance`. New connections are rejected and the server list shows
  `maintenance.motd`.
- **One server**: it is removed from routing; its players are **moved** to another server (with a
  message) instead of being disconnected; `/server` into it is refused.
- Players with `beacon.maintenance.bypass` (and operators) are never affected.
- The state is saved in `maintenance.json` and **survives restarts**.

### Network firewall and bans

```
/gban Griefer 7d Cheating             temp ban of a player (tracks their XUID too)
/gban Griefer perm Insults            permanent ban
/gban 203.0.113.7 12h Spam            ban an IP
/gban 203.0.113.0/24 Bots             ban a range (CIDR, IPv4 or IPv6)
/gunban Griefer
/banlist
/firewall                             status
/firewall allow 10.0.0.0/8            allowlist (for whitelist mode)
/firewall check 203.0.113.7           can this IP connect?
```

Durations: `30s`, `10m`, `2h`, `7d`, `2w`, combinable (`1h30m`); `perm` is permanent. A banned player
sees `messages.banned` with reason and end date. Bans live in `firewall.json`.

```yaml
firewall:
  auto-ban:
    enabled: true
    violations: 10   # excess connections...
    window: 60       # ...within 60 seconds...
    duration: 900    # ...= IP banned for 15 minutes (anti-bot / anti-flood)
  whitelist-mode: false   # true = only IPs of /firewall allow may connect
```

Automatically banned IPs are cut without a response (the bot never learns why); the local address
(127.0.0.1) is never auto-banned.

### REST, WebSocket and Prometheus API

For a web panel, a Discord bot, or monitoring. Disabled by default:

```yaml
api:
  enabled: true
  host: "127.0.0.1"   # set 0.0.0.0 only behind a firewall or an HTTPS reverse proxy
  port: 8080
  token: "..."        # generated automatically; keep it safe
```

Every request must send `Authorization: Bearer <token>` (or `?token=<token>` for a browser).
An HTTP connection idle for 60 s is closed and at most 256 connections are open at once (WebSocket
clients of `/api/events` are kept).

| Method | Path | Effect |
|---|---|---|
| GET | `/api/health` | `{"status":"ok", "players", "uptimeSeconds"}`, **no token needed** |
| GET | `/api/status` | version, uptime, players, online servers, maintenance |
| GET | `/api/players` | connected players (server, ping, version, device, IP) |
| GET | `/api/players/{name}` | one player |
| POST | `/api/players/{name}/send` | `{"server": "survival"}` |
| POST | `/api/players/{name}/kick` | `{"reason": "..."}` |
| POST | `/api/players/{name}/message` | `{"message": "..."}` |
| GET | `/api/servers` | servers: status, latency, players, full or not, maintenance, groups |
| POST | `/api/players/{name}/title` | `{"title": "...", "subtitle": "..."}` |
| POST | `/api/broadcast` | `{"message": "..."}` and/or `{"title": "...", "subtitle": "..."}` |
| GET / POST | `/api/mutes` | list / `{"player": "Griefer", "duration": "30m", "reason": "..."}` (no `duration` or `perm` = permanent) |
| DELETE | `/api/mutes/{name}` | lift a mute |
| POST | `/api/maintenance` | `{"enabled": true, "server": "survival", "delay": "5m"}` (no `server` = network; `enabled` must be `true` or `false`) |
| GET / POST | `/api/bans` | list / `{"target": "Griefer", "duration": "7d", "reason": "..."}` |
| DELETE | `/api/bans/{target}` | lift a ban |
| POST | `/api/command` | `{"command": "glist"}`: run a command, returns its output |
| GET | `/metrics` | Prometheus metrics (players, servers up/latency, maintenance, bans, mutes, chat, network delay, backpressure, memory) |
| WebSocket | `/api/events` | live events |

Examples:

```bash
curl -H "Authorization: Bearer YOUR_TOKEN" http://127.0.0.1:8080/api/status
curl -X POST -H "Authorization: Bearer YOUR_TOKEN" -d '{"message":"§eHello!"}' http://127.0.0.1:8080/api/broadcast
```

The `/api/events` WebSocket sends JSON messages `{"type": ..., "time": ..., "data": {...}}`:
`hello` (on connection), `player_join`, `player_server` (arrival on a server), `player_leave`,
`server_status` (server going down or back up), `maintenance`, `ban`.

### Customizable console

```yaml
console:
  banner: true                                            # logo at startup
  format: "§8[§7{time}§8] {level} §8» §r{message}"        # {time} {level} {logger} {thread} {message}
  time-format: "HH:mm:ss"
  levels:                                                 # text (and color) of each level
    INFO: "§bINFO "
    WARN: "§eWARN "
    ERROR: "§cERROR"
  colors: true                                            # false = plain text
  prompt: "§bbeacon §8» §r"
  title: "Beacon {version} | {online}/{max} players | {servers_online}/{servers} servers{maintenance}"
```

- `§` color codes work everywhere (format, levels, prompt, command messages).
- Command answers (`servers`, `glist`, `banlist`…) are printed without the time prefix, as readable
  tables.
- The terminal's **window title** shows live statistics (updated every 2 s).
- `reload` or `/restart` applies console changes without restarting the process.

### Dynamic MOTD

`listener.motd` and `listener.sub-motd` accept `{online}`, `{max}` and `{version}`, e.g.
`"§bMy network §7- §f{online}§7/§f{max} players"`.

### Accounts and bans in SQLite or MySQL

By default the proxy stays file-based (`accounts.json`, `firewall.json`). Set
`database.type: sqlite` (a `beacon.db` file next to `config.yml`) or `database.type: mysql`
(`host`, `port`, `name`, `user`, `password`) to move the **player accounts** (records, 2FA secrets,
trusted addresses) and the **bans** into SQL:

- On the first start with non-empty JSON files, their content is imported into the database once;
  then the database is the source of truth (whatever stale bans the JSON file still holds is ignored).
- The tables are `beacon_accounts` and `beacon_bans` (rows stored as JSON), so one MySQL schema can
  be shared with other tooling.
- The whitelist stays in `whitelist.json` (it is tiny).
- One shared connection is reused for every statement, reopened when it breaks and closed at
  shutdown — a MySQL restart does not lose the writes that follow.

### Per-group MOTD

Each group (or forced host) can have its own server-list entry in the `motds` section:

```yaml
motds:
  pvp:
    motd: "§6PvP realms §8- §fduel queues are open"
    sub-motd: "§aSeason 4 is live"
```

When a **NetherNet** player connects, their client announces the host it used
(`advertise-addresses` or the domain of a `forced-hosts` entry); if that host — or the group it maps
to — has a `motds` entry, that entry is served instead of the default. RakNet pings cannot carry a
host name, so they always show the default entry, as does maintenance.

### Beacon Link: PNX integration, server health, messages, shared data

Every PNX server (through Beacon-PNX) opens a direct connection to Beacon (the `link` section, port
19300), authenticated with the same secret as forwarding. Nothing to configure if Beacon runs on the
same machine; otherwise set Beacon's address in `link.address`.

- **Live health**: TPS, tick usage, memory, players, visible in `/servers`, the API and `/metrics`.
  Servers below `health-check.min-tps` are avoided by routing.
- **Crash detected instantly**: when a PNX dies, its link cuts at once; Beacon verifies it no longer
  answers and **moves its players within 1–2 s** (instead of ~10 s).
- **Remote commands**: `/sendcmd survival say Hello`, `/sendcmd all save-all`.
- **Messages between plugins** (proxy ↔ servers, server ↔ server) and **shared data** across all
  servers (key → value, saved in `datastore.json`).

On the PNX plugin:

```java
BeaconPnxPlugin.getLink().ifPresent(link -> {
    link.send("myplugin:stats", "{\"kills\":3}");               // to the proxy
    link.sendTo("lobby", "myplugin:announce", "Event over");    // to another server
    link.sendData("event:double-xp", "on");                      // shared data
    link.getData("event:double-xp");                             // read from the local copy
});

@EventHandler
public void onMessage(BeaconMessageEvent event) { /* getFrom(), getChannel(), getPayload() */ }
@EventHandler
public void onData(BeaconDataEvent event) { /* getKey(), getValue() */ }
```

On a Beacon plugin: `getProxy().getMessinger()` (send, broadcast, dispatchCommand),
`getProxy().getDataStore()`, the `ServerMessageEvent` event, and `server.getHealth()`.

### Connection priorities: queues

When a player asks for a **full** server (`/server minigamex`), they enter its waiting queue instead
of being rejected. They stay where they are, see their position continuously (`#2/5`) and are sent as
soon as a slot opens. Higher priority goes first:

```yaml
queue:
  enabled: true
  priorities:
    beacon.priority.vip: 10
    beacon.priority.staff: 100
  reserved-slots: 10   # slots beyond max-players reserved for priority players when the network is full
```

`/queue` shows your position, `/queue leave` leaves the queue.

### Centralized authentication: accounts, 2FA, whitelist

- **Accounts**: Beacon keeps a per-player record for the whole network (`accounts.json`): first and
  last visit, play time, last IP and server, old usernames. `/seen <player>`.
- **2FA**: `/2fa setup` gives a key to enter in Google Authenticator, Authy…, then `/2fa confirm <code>`.
  After that, from a new IP the player types `/2fa <code>`; until then their commands and chat are
  blocked by the proxy and **Beacon-PNX freezes them** on the server. A verified IP is remembered for
  `trust-days` days. To **impose** 2FA on your staff:
  `accounts.two-factor-permission: "beacon.2fa.required"` and grant that permission to the staff group.
  Warning: operators have all permissions, so they are affected too.
- **Network whitelist**: `/gwhitelist on`, `/gwhitelist add Steve` (saved in `whitelist.json`).

### Advanced firewall: countries, providers, reputation, anti-bot

```yaml
firewall:
  geo:
    country-database: "dbip-country-lite.csv.gz"   # https://db-ip.com/db/lite.php (free)
    asn-database: "dbip-asn-lite.csv.gz"
    allow-countries: [FR, BE, CH, CA]              # empty = all
    deny-countries: []
    deny-asns: [16276, 24940]                      # e.g. hosting providers (OVH, Hetzner) used by bots and VPNs
  blocklist:
    sources: ["https://iplists.firehol.org/files/firehol_level1.netset"]
    refresh-hours: 12
  anti-bot:
    enabled: true
    connections-per-second: 30   # beyond this: attack mode
    attack-minutes: 5            # during that time, only players already seen may join
```

`/firewall geo <ip>` shows the countries, ASN and lists of an IP; `/firewall attack on|off` forces
attack mode.

### Multi-proxy cluster

Several Beacons in front of the same servers, behind a DNS round-robin or a UDP load balancer:

```yaml
cluster:
  enabled: true
  name: "proxy-1"              # unique
  port: 19400
  secret: "the-same-on-all-the-proxies"
  peers: ["10.0.0.2:19400", "10.0.0.3:19400"]
```

The proxies share the player list (global count in the server list, `/glist`, `/find`, `/send` and
`/gkick` reach players of other proxies), disconnect a player that reconnects elsewhere, and copy
bans, maintenance, alerts, the whitelist, shared data and pending server switches. `/proxies` lists
them.

### Auto scaling

Beacon starts more PNX servers when a group fills and stops the idle ones:

```yaml
scaling:
  enabled: true
  groups:
    minigamex:
      template: "templates/minigame"   # a ready PNX folder: pnx.jar, pnx.yml, plugins/Beacon-PNX.jar...
      directory: "servers"
      command: ["java", "-Xmx1G", "--add-opens", "java.base/java.lang=ALL-UNNAMED", "--add-opens", "java.base/java.io=ALL-UNNAMED", "-jar", "pnx.jar"]
      ports: "19500-19599"
      min: 1
      max: 5
      scale-up-at: 0.8      # new server when 80% of slots are taken
      idle-seconds: 300     # stop an empty server after 5 min (never below min)
```

Each copy of the template receives its port (in `pnx.yml`) and its name (`{{NAME}}`/`{{PORT}}` are
replaced in its `.yml` files). A server only receives players once it answers. The group is used like
a normal group (`try: [minigamex]`, `/server minigamex`). `/scale` shows the status,
`/scale minigamex up|down` acts manually.

### Fast server transfer (experimental)

```yaml
transfer:
  mode: fast        # fast (default) or reconnect
  fast-timeout: 10
```

In `fast` mode, the player switches server **without reconnecting**: Beacon joins the new server in
the background, empties the client's world (entities, player list, boss bars, scoreboards, effects),
sends the new world and translates the player's entity id in both directions. Conditions: every
server must run **the same PNX version and the same custom content**. If anything fails or exceeds
`fast-timeout`, Beacon **automatically falls back** to the reconnect switch.

Compatibility is verified automatically, never leaving a player stuck:

- **PNX build**: Beacon-PNX announces its version (e.g. `PowerNukkitX 3.0.8-SNAPSHOT (git-9813b75)`),
  visible in `/servers`. Between two different builds, Beacon reconnects and warns in the console when
  the servers link.
- **Chunk sending**: depending on the version, PNX sends whole chunks or "sub-chunk" protocol; the
  client cannot mix chunks received in two different ways, so Beacon reads the mode and reconnects
  when it differs.
- **StartGame settings** (movement, inventories, block and item numbering, custom blocks): if they
  differ, Beacon reconnects.

### Automatic return after a crash or restart

```yaml
fallback:
  rejoin: true          # send players back to their server when it comes back
  rejoin-timeout: 300   # seconds to wait at most
```

When a server goes down (crash, restart, shutdown), its players go to a fallback server with the
message "you will be sent back to … as soon as it is up again", then Beacon sends them back
automatically as soon as the health check sees it online. A true kick (the server stays online) is
not affected, and a player who left elsewhere meanwhile is not moved.

### Network messaging

`/msg`, `/r` and `/staffchat` work across all servers; the formats are in `messages`
(`msg-sent`, `msg-received`, `staff-chat`…). `/staffchat` alone toggles staff mode: everything the
player types goes to the staff until they type it again.

### Chat moderation

The `chat` section of `config.yml` (added automatically to older configs):

```yaml
chat:
  min-interval-millis: 1000     # anti-flood between two messages
  block-repeats: true           # same message twice within 30 s
  max-length: 256
  blocked-words: [badword]      # masked as whole words with `replacement`
  replacement: "***"
  muted-commands: [me, say, tell, msg, w, whisper]   # refused to muted players
  network-join-message: "§e{player} joined the network"   # empty = none
  network-leave-message: "§e{player} left the network"
  welcome: ["§bWelcome, {player}!"]    # sent once the player has spawned
  commands-per-second: 5
  switch-cooldown-seconds: 2
  log-commands: true
```

`beacon.chat.bypass` escapes the anti-flood, repeat check, command limit and switch cooldown. Mutes
(`/gmute`), ignores and `/msgtoggle` are kept in `chat.json` across restarts.

---

## 12. Production deployment

1. **Beacon** on the public port (19132), **PNX** on internal ports.
2. **Firewall**: only expose Beacon's ports — UDP 19132 (RakNet), TCP 19132 (NetherNet signaling) and
   UDP 19136 (WebRTC media) — see section 7.2. Even if Beacon-PNX already rejects unsigned
   connections, do not leave the PNX ports open to the Internet (mandatory in `waterdog` or `none`
   modes).
3. **Secret**: one secret for the network, identical everywhere, never published. If you change it,
   change it in Beacon and in every Beacon-PNX (or let newly paired servers keep up via pairing).
4. **Clocks** synchronized (NTP) between the Beacon machine and the PNX machines (`max-age`).
5. If players connect through a **domain name** or behind a **NAT**, check that server switches send
   them back to the right address; otherwise set `transfer.public-address`
   (e.g. `play.myserver.net:19132`). For NetherNet also review `advertise-addresses`.
   With `signaling-mode: nxs`, only UDP 19136 is needed for NetherNet; back up `nethernet/`.
6. **Startup** on Linux with a service (systemd, screen…): `./start.sh`, or
   ```bash
   java -Xms1G -Xmx1G -XX:+UseG1GC -jar Beacon.jar
   ```
   Beacon also runs without an interactive console (it does not stop when standard input closes).
   Clean shutdown: `end` in the console or the SIGTERM signal; players receive the `shutdown` message.
7. **TLS signaling**: if possible, set `nethernet.tls.certificate`/`tls.key` (e.g. Let's Encrypt) so
   NetherNet signaling is served over HTTPS.
8. **Logs**: `logs/latest.log`, with automatic rotation.

### Docker

The repository has a `Dockerfile` (it builds Beacon from source) and a `docker-compose.yml`:

```bash
docker compose up -d          # build and start in the background
docker compose logs -f        # follow the log
docker attach beacon          # the console; detach with Ctrl+P then Ctrl+Q
```

- Everything Beacon writes (`config.yml`, logs, plugins, `nethernet-identity.pem`) is in `./data`.
  Edit `data/config.yml`, then type `breload` in the console (or `docker compose restart`).
- Inside the container `127.0.0.1` is the container itself: give backend servers their real address
  (a LAN IP, or the service name when the PNX servers are in the same compose file).
- Beacon runs as the unprivileged `beacon` user; the entrypoint makes `./data` writable for it.
- Memory: `JAVA_OPTS` in `docker-compose.yml` (`-Xms1G -Xmx1G` by default).
- Without the compose file: `docker build -t beacon .` then
  `docker run -it -v beacon-data:/data -p 19132:19132/udp -p 19132:19132/tcp -p 19136:19136/udp beacon`.
  With `-it` the first start runs the setup wizard.

---

## 13. Writing a Beacon plugin

Beacon plugins run **on the proxy** (not on PNX) and go in `beacon/plugins/`.

**Dependency**: `beacon-api/build/libs/beacon-api-1.0.0-SNAPSHOT.jar` in `compileOnly`.

**`src/main/resources/beacon-plugin.yml`**:

```yaml
id: welcome
name: Welcome
version: 1.0.0
main: com.example.welcome.WelcomePlugin
description: Greets players
authors: [Me]
depends: []        # required plugins (loaded before)
soft-depends: []   # optional plugins
```

**Main class**:

```java
package com.example.welcome;

import org.pnx.beacon.api.event.Subscribe;
import org.pnx.beacon.api.event.player.LoginEvent;
import org.pnx.beacon.api.event.player.ServerConnectedEvent;
import org.pnx.beacon.api.plugin.BeaconPlugin;

import java.time.Duration;

public class WelcomePlugin extends BeaconPlugin {

    @Override
    public void onEnable() {
        getProxy().getEventManager().register(this, this);

        getProxy().getCommandManager().register(this, "ping", (source, args) ->
                source.sendMessage("§aPong!"));

        getProxy().getScheduler().repeat(this,
                () -> getProxy().broadcast("§7Save the date!"),
                Duration.ofMinutes(10), Duration.ofMinutes(10));
    }

    @Subscribe
    public void onLogin(LoginEvent event) {
        if (event.getPlayer().getName().equalsIgnoreCase("Banned")) {
            event.deny("§cYou are banned from this network.");
        }
    }

    @Subscribe
    public void onConnected(ServerConnectedEvent event) {
        event.player().sendMessage("§eWelcome to §6" + event.server().getName());
    }
}
```

**Available events**:

- `ProxyInitializeEvent`, `ProxyShutdownEvent`
- `LoginEvent` (cancellable)
- `PlayerChatEvent` (cancellable, message can be rewritten), `PlayerCommandEvent` (cancellable)
- `ChooseInitialServerEvent` (choose the first server)
- `ServerPreConnectEvent` (before each connection to a server)
- `ServerConnectedEvent`
- `KickedFromServerEvent` (choose between redirect and disconnect)
- `DisconnectEvent`

`@Subscribe(order = PostOrder.EARLY)` sets the priority. A plugin's listeners, commands and tasks are
removed automatically at shutdown.

`ProxyServer` also provides: players, servers (`registerServer` / `unregisterServer` at runtime),
permissions (`setPermissionProvider` to hook LuckPerms or a database), scheduler. On `Player`:
`connect(server)`, `sendTitle`, `sendPopup`, `sendTip`, `getPing`, `getXuid`, `getDeviceOs`,
`getAddress`…

---

## 14. Troubleshooting

| Symptom | Likely cause / fix |
|---|---|
| Beacon refuses to start, listing errors | Error in `config.yml`: each line names the offending key. |
| `unknown setting '...' is ignored, did you mean '...'?` | A misspelt or misplaced key in `config.yml`: Beacon kept the default value. Fix the name, often the suggested one. |
| `Java is not installed` / `needs Java 25` from `start.sh` / `start.bat` | Install Java 25 (Temurin), or set `JAVA` to its `java` executable. |
| `Port 19132 ... already in use` | Another Beacon, a server, or Minecraft already uses this port: stop it or change `listener.port`. |
| Beacon commands do not appear in suggestions | Check the player's permissions. If they are right, set the `org.pnx.beacon.proxy.session` logger to `debug`: Beacon explains there whether it could read the server's command list (it then forwards chat unchanged). |
| `Server lobby is not answering` | PNX down, wrong port (the `pnx.yml` port wins over `--port`), or firewall. In Docker, `127.0.0.1` is the container itself. |
| "Could not verify your Xbox Live identity" | No Internet access on the Beacon machine, or Xbox services are down. For an offline-only test: `online-mode: false`. |
| "Please join through the network address." when joining through Beacon | Secret differs between Beacon and Beacon-PNX, or clocks drift more than `max-age`. |
| `Network thread ... has been stuck for ... ms` | Code blocked a network thread (often a plugin doing I/O or waiting in an event): the stack logged with it names it. Move that work off the event or into the scheduler. |
| `... took more than 10000 ms in ... of ...; Beacon went on without waiting for it` | A plugin's event handler never returned; Beacon carried on without it, refusing a cancellable event (the login, the switch, the chat message or the command). Fix the plugin named. |
| PNX: `InaccessibleObjectException` when loading plugins | Start PNX with `--add-opens java.base/java.lang=ALL-UNNAMED`. |
| "Your game is out of date" / "does not support this version" | The game version is not supported by Beacon or by your PNX. Game and PNX must be compatible. |
| The game on the same PC cannot find `127.0.0.1` | Use the `CheckNetIsolation` command of section 6.5. |
| Server switches loop or send elsewhere | Set `transfer.public-address` to the proxy's public address. |
| A player stays stuck ~10 s when a PNX crashes | Normal for now without Beacon-PNX's link: this is the RakNet timeout (see limitations). |
| NetherNet players see a trust prompt about the identity | The first connection always asks; it reappears if `nethernet-identity.pem` changed. Keep the file. |
| NetherNet players cannot connect through the router | Forward TCP 19132 and UDP 19136 as well; see section 7.2. |
| No logs | Check `logs/latest.log`; launch from the folder that contains `config.yml`. |

For more detail on a refused connection, specific reasons live in `logs/latest.log`.

---

## 15. Known limitations

- **Fast server transfer**: experimental. Tested with the test bot on two real PNX servers (the
  player goes from one to the other without reconnecting, the old player leaves, the new one
  appears), but **reduced experience in a real client has not been verified**: test it; the
  `reconnect` mode can be forced if it misbehaves.
- **Server crash**: ~1–2 s with Beacon-PNX and the link, ~10 s without (RakNet timeout).
- **GeoIP**: the DB-IP databases are downloaded by you (free, updated monthly).
- **`Player#getPing` = -1** on the PNX side when `override-player-address` is enabled (use
  `Player#getPing` on the Beacon side in a Beacon plugin if needed).
- **NetherNet**: the transport is new; signaling run behind a reverse proxy is untested. WebRTC
  requires UDP reachability to `webrtc-port`; pure-UDP-blocked networks must use TURN (`ice-servers`).
- **Tested**: with the test bot (connection, spawn, commands, server switches, server crash) on two
  real PNX 3.0.5 and with the automated tests (built and tested against PNX 3.0.8 since). **Not yet tested thoroughly with a real Minecraft
  client**: that is the purpose of the checklist in section 6.
- Built-in permissions (operators, defaults, groups) are enough for most networks; a plugin can hook
  a more complete system (`setPermissionProvider`).

---

## 16. Roadmap

Implemented:

- ✅ Reliable proxy: lightweight relay without decoding, encryption, Xbox Live, game version handling
- ✅ Signed forwarding + Beacon-PNX plugin (real IP, anti-impersonation, IP bans)
- ✅ Two transports: RakNet **and** NetherNet (WebRTC) on the same listener
- ✅ Health check, automatic fallback, clean handling of dead servers
- ✅ Connection and attempt limits per IP, packet limit
- ✅ Forced hosts, restricted servers, permissions
- ✅ Plugin API (events, commands, scheduler, permissions, dependencies)
- ✅ Runtime config reload

Network features:

- ✅ **Smart routing**: server groups, strategies (player count, latency, random), full servers avoided
- ✅ **Smart maintenance**: network or server, countdown, player evacuation, staff bypass
- ✅ **Network firewall**: player / IP / CIDR range bans, temporary bans, anti-flood auto-ban, whitelist
- ✅ **REST, WebSocket and Prometheus API**: administration, live events, metrics
- ✅ **Console**: customizable format, colors, banner, prompt and window title
- ✅ **Config auto-update**: new options appear alone in `config.yml`
- ✅ **Server pairing**: one-command install of Beacon-PNX servers, persisted in `paired-servers.json`
- ✅ **PNX integration (Beacon Link)**: plugin messages, shared data, remote commands
- ✅ **Advanced server health**: live TPS/memory, slow servers avoided, crash detected in 1–2 s
- ✅ **Connection priorities**: per-server queues, VIP priorities, reserved slots
- ✅ **Per-group MOTD**: one server-list entry per group or forced host (NetherNet clients)
- ✅ **Optional SQL storage**: accounts and bans in SQLite or MySQL, with a one-time JSON import
- ✅ **Centralized authentication**: network accounts, 2FA (TOTP) with player freeze, whitelist
- ✅ **Advanced firewall**: countries and ASNs (GeoIP), reputation lists, anti-bot attack mode
- ✅ **Multi-proxy cluster**: players, bans, maintenance, alerts, data and transfers shared
- ✅ **Auto scaling**: servers started and stopped by load, from a template
- 🧪 **Fast server transfer**: server switch without reconnection (automatic fallback, PNX
  compatibility verified)
- ✅ **Automatic return**: players go back to their server when it restarts
- ✅ **Network messaging**: private messages across servers, staff chat

Ideas for later: Discord webhooks, a web panel on top of the API, inventory sync across servers via
the Link, optional Redis for very large clusters.

---

## 17. For developers

```
Beacon/
├── settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml   (centralized versions)
├── beacon-forwarding/   ForwardingCodec: token "v1.<data>.<HMAC-SHA256>"
├── beacon-api/          public interfaces (org.pnx.beacon.api)
├── beacon-proxy/        the proxy (org.pnx.beacon.proxy)
│   ├── network/         RakNet + NetherNet listeners, codecs, BedrockConnection, compression
│   ├── auth/            Xbox Live, encryption, identity signing
│   ├── session/         ClientLoginHandler, ProxiedPlayer, BackendConnection, tickets
│   ├── server/          registry, ping and Router (groups, strategies)
│   ├── maintenance/     MaintenanceManager (maintenance.json)
│   ├── security/        Firewall, IpRange, Moderation (firewall.json)
│   ├── api/             REST API, WebSocket, Prometheus metrics (Netty HTTP)
│   ├── link/            Beacon Link (TCP with Beacon-PNX), pairing and shared data
│   ├── queue/           waiting queues and priorities
│   ├── account/         accounts, 2FA (TOTP), whitelist
│   ├── cluster/         multi-proxy cluster
│   ├── scaling/         auto scaling (process launcher, templates)
│   ├── command/ console/ event/ plugin/ permission/ scheduler/ config/
│   └── src/test/        unit tests + end-to-end tests (fake servers and clients over RakNet)
└── beacon-pnx/          PowerNukkitX plugin
```

- Protocol library: the PNX fork of Cloudburst Protocol (`org.powernukkitx.protocol`,
  `3.0.0.Beta8-SNAPSHOT`, the one PNX 3.0.8 uses), `netty-transport-raknet` and the
  CloudburstMC **NetherNet** transport (`netty-transport-nethernet` + `libdatachannel-java`, from
  `https://repo.opencollab.dev/maven-snapshots/`), to speak exactly like the clients.
- Run the tests: `gradlew.bat test`. The end-to-end test (`EndToEndTest`) starts a real Beacon with
  fake servers and fake RakNet clients: connection, encryption, forwarding, relay, server switches,
  kick and fallback, dead server, huge packets, shutdown.
- Run the proxy from Gradle: `gradlew.bat :beacon-proxy:run` (working directory
  `beacon-proxy/run/`).
