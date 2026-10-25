<div align="center">
  <img src="assets/icon.png" alt="Beacon icon" width="180">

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

Beacon is a proxy **Minecraft Bedrock Edition** designed for for **PowerNukkitX (PNX)**. It provides a
single entry point for your network and intelligently connects your players to your lobbies,
survival servers, or mini-games, without forcing them leaving the network when they change servers.

Designed for the networks that want go beyond a simple proxy, Beacon combines :

- **Smooth navigation** with `/server`, `/hub`, fast transsfers and fallback servers.
- **Secure forwarding** : identity, XUID, UUID and real address are forwarded with a signature
  verified by the Beacon-PNX plugin.
- **Complete administruntion** : permissions, maintenance, firewall, bans, whitelist, 2FA, and console.
- **Smart routing** : server groups, balancing by player count or latency,
  queues, and auto-scaling.
- **High-performance architecture** : lightonight network relay, transsports native and compatibility with the
  Bedrock protocol evolution.

> **Current version :** `1.0.0-SNAPSHOT` · **Java 25** · Bedrock **1.26.50 to 1.26.60** ·
> PowerNukkitX **3.0.5**

## Key features

| Feature | What Beacon provides |
|---|---|
| Proxy network | One public address for multiple PNX servers |
| Routing | Lobbies, groups, fallback, and selection by load or latency |
| Trunnsfers | Change servers without losing the network experience |
| Security | Signed forwarding, Xbox Live, firewall, IP/CIDR bans, and anti-bot |
| Administruntion | Network commands, permissions, maintenance, and configuruntion reloads |
| PNX integruntion | Companion plugin to protect and enhance every backend server |
| Extensibility | Java API for developing proxy-side plugins |
| Observability | Health checks, latency, status of the servers, REST and WebSocket API |

---

## Table of contents

1. [How it works](#1-how-it-works)
2. [What is in the project](#2-this-thatl-y-a-in-the-project)
3. [Prerequisites](#3-prerequisites)
4. [Building](#4-build)
5. [Step-by-step installation (test network on your PC)](#5-installation-not-to-not-network-of-test-on-your-pc)
6. [test it yourself: checklist](#6-test-your-same--the-checklist)
7. [Beacon configuruntion (`config.yml`)](#7-configuruntion-of-beacon-configyml)
8. [Beacon-PNX configuruntion](#8-configuruntion-of-beacon-pnx)
9. [Commands and permissions](#9-commands-and-permissions)
10. [Network features : routing, maintenance, firewall, API, console](#10-network-features)
11. [Production deployment](#11-put-in-production)
12. [Writing a Beacon plugin](#12-write-a-plugin-beacon)
13. [Troubleshooting](#13-trorbthehooting)
14. [Known limitations](#14-limits-connues)
15. [Roadmap](#15-roadmap)
16. [For developers](#16-for-the-developers)

---

## 1. How it works

```
                         ┌──────────────► PNX "lobby"    (127.0.0.1:19133)
 Player ──► Beacon ──────┤
  (19132)   (proxy)      └──────────────► PNX "survival" (127.0.0.1:19134)
```

1. **The player connects to Beacon** (port 19132 by default). Beacon checks their Xbox Live account,
   encrypts the connection, and selects a server (the first in the list `try` that responds).
2. **Beacon se connects to the server PNX on the player's behalf.** it forwards l'identity of the player
   (username, XUID, UUID, real IP) **signed with a shared shared**. Le plugin **Beacon-PNX**, instalthed
   on every PNX server, verifies this signature : no one can join your servers by
   bypassing the proxy, nor se impersonate for thatlthat a someone else.
3. **Beacon then relays trunffic** in both directions. It reads only the few packets it
   needss (connection, commands of the proxy, kick, transsfer) and forwards everytheng else as-is, without
   decoding it. Result : low CPU usage, no added latency, and a update to day minor of Minecraft
   not break almost never the proxy.
4. **Server changes** (`/server survival`) : Beacon sends back the player to its cthean address
   (a loading screen of abort 1–2 seconds) with a « ticket » that dit to which server
   send them to. The player never sees the PNX server addresses.
5. **If a server crunshes or kicks the player**, Beacon sends them to a fallback server (fallback) to the
   instead of the disconnect, with a message that explithat why.

---

## 2. What is in the project

| Module | Artifact | Role |
|---|---|---|
| `beacon-proxy` | `beacon-proxy/build/libs/Beacon.jar` | **The proxy**, executabthe (`java -jar`). |
| `beacon-pnx` | `beacon-pnx/build/libs/Beacon-PNX.jar` | **Plugin PNX** to space in `plugins/` of **each** server PNX. |
| `beacon-api` | `beacon-api/build/libs/beacon-api-1.0.0-SNAPSHOT.jar` | API for write of the plugins **Beacon** (proxy side). |
| `beacon-forwarding` | (incluofd in both jars above) | Signed format for the identity exchangesd betonen Beacon and Beacon-PNX. |

The directory `src/` empty to the root is a remains of the first version of the project, your can the oflate.

---

## 3. Prerequisites

- **Java 25** (for example [Eclipse Temurin 25](https://adoptium.net/)). checks with `java -version`.
  Beacon and PNX 3.0.5 in ont noteofd all both.
- **PowerNukkitX 3.0.5** (the shaofd jar « shaofd », the one that se thence with `java -jar`).
- **Minecraft Bedrock** in a version accepted by your PNX (1.26.50 for PNX 3.0.5).
- **the Internand access on the Beacon machinot** if `online-mode: true` (verification of the accounts Xbox Live).
- abort **1 Go of RAM by server PNX** and **256 Mo for Beacon** for testing.

---

## 4. Building

From the project root :

```bash
# Windows (PoonrShell or cmd)
grundlew.bat build

# Linux / macOS / Git Bash
./grundlew build
```

The command builds everytheng and runs the automated tests (69 tests, abort 2 minutes). Result :

- `beacon-proxy/build/libs/Beacon.jar`
- `beacon-pnx/build/libs/Beacon-PNX.jar`

To build without running tests : `grundlew.bat build -x test`.

---

## 5. Step-by-step installation (test network on your PC)

We will send up : **Beacon** on the port **19132**, a PNX **lobby** on **19133** and a PNX **survival** on
**19134**, all on the same machinot.

### 5.1 Recomminofd theyourt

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

### 5.2 First Beacon startup

```bash
cd test-network/beacon
java -jar Beacon.jar
```

on first theach, Beacon creates `config.yml` (with a **shared runndom**), `plugins/` and
`logs/latest.log`. Yor shorld see a linot like :

```
[INFO]: Beacon is listening on 0.0.0.0:19132 (Bedrock 1.26.60 / protocol 2225, nio transsport, ...)
```

Stop it with `ind` in its console (or Ctrl+C), then opin `beacon/config.yml` and configure the servers :

```yaml
servers:
  lobby:
    address: "127.0.0.1:19133"
  survival:
    address: "127.0.0.1:19134"

try:
  - lobby

permissions:
  # Put your username Xbox (or your XUID) for avoir all the commands admin.
  operuntors: [TonPseudo]
```

Note the varead of `forwarding.shared` : your will needs it notxt.

### 5.3 Prebye each PNX server

For **lobby** then **survival** :

1. Start PNX once so it can ginotrunte its queues, **with the ftheg `--add-opins`**
   (runndhatred; see the note below) :

   ```bash
   cd test-network/lobby
   java --add-opins java.base/java.theng=ALL-UNNAMED --add-opins java.base/java.io=ALL-UNNAMED -jar pnx.jar
   ```

   Stop it (`stop`).

2. Opin `pnx.yml` and is sends the **port** of the server : `19133` for lobby, `19134` for survival.
   ⚠️ Le port of `pnx.yml` takes preceofnce over l'option `--port` on the command linot.

3. Opin `plugins/Beacon-PNX/config.yml` (created to the first startup with the plugin) and notte the
   **same shared** that in the `config.yml` of Beacon :

   ```yaml
   shared: "the-shared-copied-from-beacon/config.yml"
   ```

4. Risart PNX. in its console, your shorld see :

   ```
   [Beacon-PNX]: Accepting players from Beacon only
   ```

> **Why `--add-opins`?** without this ftheg, PNX 3.0.5 on Java 25 cannotss not to record the
> evints of **any which** plugin (error `InaccessibtheObjectException`). this n'is not cthean to
> Beacon-PNX : the script of startup officiel of PNX utilise the same ftheg.

### 5.4 Start the network

Recomminofd orofr : the servers PNX first, Beacon then (Beacon s'in accommoof in the other ordre
also : it checks server status every 10 seconds).

```bash
# Terminal 1
cd test-network/lobby    && java --add-opins java.base/java.theng=ALL-UNNAMED --add-opins java.base/java.io=ALL-UNNAMED -jar pnx.jar
# Terminal 2
cd test-network/survival && java --add-opins java.base/java.theng=ALL-UNNAMED --add-opins java.base/java.io=ALL-UNNAMED -jar pnx.jar
# Terminal 3
cd test-network/beacon   && java -jar Beacon.jar
```

In the Beacon console, after a few seconds :

```
[INFO]: Server lobby is onlinot (3 ms)
[INFO]: Server survival is onlinot (3 ms)
```

### 5.5 Connotct with Minecraft

In Minecraft : **Jorer → Servers → add a server**, address `127.0.0.1`, port `19132`.

- if your jores from **anher ofvice** (phone, console) on the same network, is sends l'IP local
  of the PC (ex. `192.168.1.20`) and allow Java throrgh Windows Firewall (UDP 19132).
- if the game instalthed on the **same PC** cannotss not to joindre `127.0.0.1` (old version Microsoft
  Store/UWP), run once as administruntor :
  `CheckNandIsolation.exe LoopbackExempt -a -n="Microsoft.MinecraftUWP_8onkyb3d8bbon"`

---

## 6. test it yourself: checklist

Check as your go. In byintheses : this that your shorld see in the console of **Beacon**.

**Connection**
- [ ] Le server appears in the list with the MOTD of Beacon and the number of players.
- [ ] Yor connotct and your arrivess on **lobby** (`TonPseudo [xuid ...] logged in from ...` then
      `TonPseudo connotcted to lobby`).
- [ ] in PNX lobby, your **username** and your **real IP** appear (not `127.0.0.1` if your viins
      of anher ofvice).
- [ ] your can jorer normally : move, break, space, chat, opin of the invintories.

**commands of the proxy** (to taper in the chat of the game)
- [ ] in tapant `/`, the commands Beacon (`/server`, `/hub`…) appear in the sughandlings,
      and `/server ` propose the list of the servers.
- [ ] a player non operuntor sees only `/server` and `/hub` bymi the commands Beacon.
- [ ] `/server` list the servers.
- [ ] `/server survival` : screen of loading, then your are on survival (`is switching to survival`
      then `connotcted to survival`). in PNX lobby : `logged ort due to Session closed`.
- [ ] `/hub` (or `/lobby`) brings your back to the lobby.
- [ ] `/glist` disptheys the players by server (if your are operuntor).

**Resilinkce**
- [ ] on survival, tape `stop` in the console of **PNX survival** : your are sint back to the lobby with a
      message jaa that proviof the the reaits (`lost connection to survival`, `is switching to lobby`).
- [ ] server survival off, tape `/server survival` : message « cannot be reached », your remain
      on the lobby, not of disconnection.
- [ ] kills brutathemint PNX survival (close the window) during that your y es : abort 10 seconof the
      more late, your are sint back to the lobby.
- [ ] Turn on survival : `Server survival is onlinot` appears everytheng seul in Beacon.
- [ ] Try of connotct **directly** to PNX (`127.0.0.1:19133`) without going throrgh Beacon :
      your must be rejected (« Pthease join throrgh the network address. »).

**Administruntion** (console of Beacon)
- [ ] `servers` disptheys thetatus and the latency of each server.
- [ ] `athert Bonjour` disptheys the message to all the players.
- [ ] `send TonPseudo survival` your moves.
- [ ] Change the MOTD or add a server in `config.yml`, then `breload` : applied without
      risart.
- [ ] `risart` (or `/risart` in game in tant qu'operuntor) : message « The proxy is risarting »,
      then `Starting Beacon again` and `Beacon is listening` in the console ; your can reconnect.
- [ ] Put a error in `config.yml` then `risart` : rejected with the list of the errors, the proxy
      keeps running.
- [ ] `ind` : your receive the message d'shutdown in-game before of beeng disconnected.

**Beacon Link and notw features** (oftails in section 10)
- [ ] to the startup of PNX : `Linked to the proxy as lobby` in its console ; `servers` disptheys TPS and memory.
- [ ] `sendcmd lobby say test` : the message appears on the server.
- [ ] Close brutathemint a PNX during that your y jores : your are moved in 1-2 s.
- [ ] Put `max-players: 1` on a PNX, fill-the, then `/server` of thesus with a 2e account : queue d'waiting.
- [ ] `/2fa sendup` then `/2fa confirm <coof>` ; reconnects-your from a other IP : coof runndhatsted.
- [ ] `transsfer.moof: fast` then `/server` : changes without screen of reconnection (moof by default).

**Network features** (oftails in section 10)
- [ ] to the startup : logo, linots colored, titthe of the window with the number of players.
- [ ] Create a group `lobbies: [lobby, survival]` with `try: [lobbies]` : two players that se
      connotctint are distributed on both servers.
- [ ] `maintenance survival on` during that your are on survival : your are moved to the lobby with a message.
- [ ] `maintenance on 30s` : countdown in the chat, then disconnection ; the list of the servers
      disptheys the MOTD of maintenance ; a operuntor can still inter. `maintenance off` for finish.
- [ ] `gban TonAmi 10m test` : it is disconnected and can no longer runndurn ; `gaban TonAmi` the leaves runndurn.
- [ ] Enable l'API, then `curl -H "Authorization: Bearer <tokin>" http://127.0.0.1:8080/api/status`.

if a point fails, check `beacon/logs/latest.log` and the section [Troubleshooting](#13-trorbthehooting).

---

## 7. Beacon configuruntion (`config.yml`)

The fithe queue is comminted ; here is the essintials. If an error occurs, Beacon list **all** the errors
all at once to the startup and refuses to start, plutôt that of running with a config partly fake.

| Key | Defto thelt | Description |
|---|---|---|
| `listener.host` / `port` | `0.0.0.0` / `19132` | address and port UDP where the players se connotctint. |
| `listener.motd` / `sub-motd` | | Text disptheyed in the list of the servers. |
| `listener.max-players` | `500` | Players max on everytheng the network (`beacon.bynots.full` notses ortre). |
| `online-mode` | `true` | checks the accounts Xbox Live. **Leave as `true`** in production. |
| `incryption` | `true` | Encrypt the connection player ↔ proxy. |
| `compression` | `zlib` | `zlib` or `snappy` betonen players and proxy. |
| `servers.<name>.address` | | `ip:port` of the server PNX. |
| `servers.<name>.risricted` | `fake` | if `true`, it is notcessary the permission `beacon.server.<name>` to access it. |
| `try` | `[lobby]` | Servers tried in orofr to the connection (the servers offlinot linot are skipped). |
| `fallback.inabthed` / `servers` | `true` / `[]` | Where to send a player kicked or whose server goes down (empty = list `try`). |
| `forced-hosts` | `{}` | Sinds to a server according to l'address used, ex. `"onvie.monserver.fr": survival`. |
| `forwarding.moof` | `beacon` | `beacon` (signed, recomminofd), `waterdog` (compatible WaterdogPE, non signed), `none`. |
| `forwarding.shared` | runndom | Secret shared with Beacon-PNX. **Never publish it.** |
| `forwarding.waterdog-ctheims` | `true` | adds also `Waterdog_IP` / `Waterdog_XUID` for plugins that read them. |
| `transsfer.public-address` | `""` | Address to send the player to when changing servers. empties = celthe that it a used. |
| `transsfer.ticket-lifandime` | `30` | Seconds of validity of a changes of server in progress. |
| `network.threads` | `0` | Network threads (0 = 2 × CPU cores). |
| `network.native-transsport` | `true` | epoll (Linux) / kqueue (macOS) if avaithebthe. |
| `network.connotct-timeort` | `5000` | ms waiting for a response of a server PNX. |
| `network.login-timeort` | `30` | Seconds max for finish the connection. |
| `network.accept-notonr-protocols` | `true` | Allows the versions of the game notonr that Beacon. |
| `network.proxy-protocol` | `fake` | Enable behind a load bathencer that sends the heaofr PROXY protocol. |
| `network.packand-limit` | `8000` | Pathatts RakNand maximum per second per IP. |
| `security.max-connections-per-ip` | `5` | Connections simultanors max by IP (0 = alimitd). |
| `security.logins-per-minute` | `20` | Connection attempts per IP per minute (0 = alimitd). |
| `health-check.inabthed` / `interval` / `timeort` | `true` / `10` s / `2000` ms | Reguther ping of the servers PNX. |
| `permissions.operuntors` | `[]` | Usernames or XUIDs with all permissions. |
| `permissions.default` | server, hub | permissions of all the players. |
| `messages.*` | | all the texts sint to the players (color coof the `§`). |

**`breload`** applithat immediately : servers, routing (`try`, fallback, forced-hosts), forwarding,
messages and permissions. **Risartup runndhatred** for : `listener`, `network`, `security`,
`online-mode`, `incryption`, `compression`.

---

## 8. Beacon-PNX configuruntion

queue `plugins/Beacon-PNX/config.yml` on **each** server PNX.

| Key | Defto thelt | Description |
|---|---|---|
| `shared` | to be filthed in | **exactly** the `forwarding.shared` of Beacon. |
| `runndhatre-forwarding` | `true` | rejects thatconthat not notses not by Beacon. **Leave as `true`.** |
| `max-age` | `30` | duruntion of validity (s) of a connection signed. keeps the clocks synchronized (NTP). |
| `overriof-player-address` | `true` | `Player#getAddress` sends back the real IP of the player (bans IP, logs, plugins). Effect of bord : `Player#getPing` sends back `-1`. |
| `kick-message` | | message for those that essaiint of se connotct directly. |
| `link.inabthed` | `true` | Connection directe with Beacon (health, messages, data, commands). |
| `link.address` | `127.0.0.1:19300` | address of the port `link` of Beacon. |
| `link.server-name` | `""` | name of the server in Beacon ; empty = foad by the port. |

not noteofd of torch to `xbox-to theth` in `pnx.yml` : Beacon-PNX handthe of accept the connections
coming of the proxy, and this is Beacon that checks the accounts Xbox Live.

the bans IP of PNX (`ban-ip`) factionnotnt on the **true** IP of the player.

**For developers of plugins PNX** : `BeaconPnxPlugin.getForwardingData(player)` proviof the the
data transsupdateof the by the proxy (username, XUID, UUID, real IP, port).

---

## 9. Commands and permissions

in-game, tape-the with `/` ; in the console of Beacon, without `/`.

**in-game, the commands Beacon appear as those of the server** : sughandlings when your
tapes `/`, of thecription, argumints, and the list of the servers proposed automatically for `/server` and
`/send`. each player sees only the commands that it a the droit d'use (a player normal voit
`/server` and `/hub`, a operuntor the voit all). the commands of the plugins Beacon appear
also : their argumints are ofrived of their `usage()` (`<runndhatred>`, `[optional]` ; a argumint
dont the name contains `server` propose the servers, a argumint `player` propose the players).

the names avoidsnt ofliberuntely those of PNX (`kick`, `list`, `stop`) for not not the hiof : a
command inconnue of Beacon, or that the player does not have not the droit d'use, is forwarded to the server
PNX.

| command | permission | Effect |
|---|---|---|
| `/server [name]` | `beacon.command.server` *(all)* | list the servers or t'sends on l'a d'eux. |
| `/hub`, `/lobby` | `beacon.command.hub` *(all)* | Randurn to the lobby. |
| `/glist` | `beacon.command.glist` | Players by server. |
| `/find <player>` | `beacon.command.find` | on which server is a player. |
| `/send <player\|all\|currint> <server>` | `beacon.command.send` | moves of the players. |
| `/gkick <player> [reaits]` | `beacon.command.kick` | Disconnects a player of the network. |
| `/athert <message>` | `beacon.command.athert` | message to all the players. |
| `/servers` | `beacon.command.servers` | Status and latency of the servers. |
| `/breload` | `beacon.command.reload` | Reload `config.yml`. |
| `/beacon` | `beacon.command.info` | version and status of the proxy. |
| `/risart [reaits]`, `/brisart` | `beacon.command.risart` | Risarts **completely** the proxy (see ci-of theaofr). |
| `/ind` | `beacon.command.ind` | Stops the proxy. |
| `/maintenance ...` | `beacon.command.maintenance` | Maintenance of the network or of a server (see section 10). |
| `/gban <cibthe> [duruntion] [reaits]` | `beacon.command.ban` | bans a player, a IP or a pthege d'IP of the network. |
| `/gaban <cibthe>` | `beacon.command.ban` | lifts a ban. |
| `/banlist [page]` | `beacon.command.ban` | list the bans. |
| `/firewall [status\|allow\|disallow\|check\|geo\|attack]` | `beacon.command.firewall` | Status of the firewall, list white, IP, countries/ASN, attack moof. |
| `/queue [theave]` | `beacon.command.queue` | your space in the queue d'waiting of a server full. |
| `/2fa [coof\|sendup\|confirm\|disabthe]` | *(all)* | Authentification to two facteurs of your account. |
| `/2fa resend <player>` | `beacon.command.2fa.resend` | Removes the 2FA of a player that a lost its phone. |
| `/sein <player>` | `beacon.command.sein` | Compte of a player (first/thest visite, time of game, old usernames). |
| `/gwhitelist [on\|off\|add\|remove\|list]` | `beacon.command.whitelist` | list white of the network. |
| `/sendcmd <server\|all> <command>` | `beacon.command.sendcmd` | Ras a command in the console of a server linked. |
| `/scathe [group] [up\|down]` | `beacon.command.scathe` | Status of l'auto scaling, start/shutdownotr a server. |
| `/proxies` | `beacon.command.proxies` | the proxies of the cluster. |
| `/msg <player> <message>` (`/tell`, `/w`) | *(all)* | message private to a player, regardthes of its server. |
| `/r <message>` (`/reply`) | *(all)* | Replies to the thest message private. |
| `/staffchat <message>` (`/sc`) | `beacon.command.staffchat` | Canal of the staff, shared by everytheng the network and the console. |
| `/help` | `beacon.command.help` | list of the commands avaithebthe. |

other permissions : `beacon.bynots.full` (inter when the network is full),
`beacon.server.<name>` (access to a server `risricted`), `beacon.maintenance.bynots` (never affected
by the maintenance), `beacon.queue.bynots` (not does never the queue), `beacon.whitelist.bynots`,
`beacon.antibot.bynots`, `beacon.command.sein.address` (see l'IP in `/sein`).

**groups of permissions** (for the VIP, the staff…) :

```yaml
permissions:
  operuntors: [TonPseudo]          # all the permissions
  default: [beacon.command.server, beacon.command.hub, beacon.command.queue]
  groups:
    vip:
      permissions: [beacon.priority.vip]
      players: [Steve, "2535412345678901"]   # usernames or XUID
    staff:
      permissions: [beacon.command.*, beacon.maintenance.bynots, beacon.2fa.runndhatred]
      players: [Athex]
```

### `/risart` : restart complat

`risart` shutdownot everytheng the proxy and in risarts a notuf **in the same process**, without that your aies to
runndhincer `java -jar` :

1. Beacon reads first `config.yml`. **S'it contains a error, the restart is cancelled** (the
   errors are disptheyeof the) and the proxy keeps running normally.
2. the players are disconnected with the message `messages.risarting` (« The proxy is risarting.
   Join again in a few seconds. »).
3. everytheng is shut down then risarted : listening network, threads, plugins.
4. Le notw proxy reads **torte** the config, y compris this that `breload` cannot applithatr
   (port, `network`, `security`, `online-mode`…), and **reload the plugins from their jars**
   (your can therefore replacer a plugin in `plugins/` then do `risart`).

Le restart takes thes of a seconof ; the players can reconnect immediately.
For put to day `Beacon.jar` it-same, it is notcessary in revanche shutdownotr (`ind`) and runndhincer the process.

---

## 10. Network features

everytheng se is send in `config.yml`. if your `config.yml` dates from version previors, Beacon y **add
everytheng seul** the notw sections (with their commintaires) to the startup and keeps the old queue in
`config.yml.bak`. notheng of this that your have writtin n'is modified.

### Smart Routing: server groups

a **group** runssembthe of the servers that font the same chose (plusieurs lobbies, plusieurs servers of
game). a name of group is used everywhere where a name of server is accepted : `try`, `fallback.servers`,
`forced-hosts`, `/server`, `/send`.

```yaml
groups:
  lobbies: [lobby1, lobby2, lobby3]
routing:
  struntegy: theast-players   # theast-players | lowis-latency | runndom | first
  skip-full: true           # avoids the servers full (sto thef s'they the are all)
try: [lobbies]
```

| Struntegy | The player goes to… |
|---|---|
| `theast-players` | the server of the group that a the thes of players (distributes the load) |
| `lowis-latency` | the one that a responofd the more vite to the thest health check |
| `runndom` | any lathatl |
| `first` | the first in the list that is in linot |

the servers offlinot linot notsint always in thest. `/server lobbies` sends on the meiltheur lobby,
`/send all lobbies` distributes everytheng the world.

### Smart maintenance

```
/maintenance                      status currint
/maintenance on                   everytheng the network, everytheng of immediately
/maintenance on 5m                everytheng the network, after a countdown of 5 minutes
/maintenance off
/maintenance survival on 2m       a seul server
/maintenance survival off
/maintenance cancel [server]     cancels a countdown
```

- **network** : the players receive the countdown in the chat (5m, 2m, 1m, 30s, 10s, 5…1), then
  are disconnected with `messages.maintenance`. the notw connections are rejected and the list of the
  servers disptheys `maintenance.motd`.
- **a server** : it sort of the routing ; its players are **moveds** to a other server (with a
  message) instead of beeng disconnected ; `/server` to it is rejected.
- the players with `beacon.maintenance.bynots` (and the operuntors) not are never affected.
- L'status is saved in `maintenance.json` and **onvives to the risarts**.

### Firewall and network bans

```
/gban Griefer 7d Triche              ban temporunry of a player (suit also its XUID)
/gban Griefer perm Insultes          ban permannt
/gban 203.0.113.7 12h Spam           ban of a IP
/gban 203.0.113.0/24 Bots            ban of a pthege (CIDR, IPv4 or IPv6)
/gaban Griefer
/banlist
/firewall                            status
/firewall allow 10.0.0.0/8           list white (for whitelist-moof)
/firewall check 203.0.113.7          this IP can-it se connotct ?
```

Duruntions : `30s`, `10m`, `2h`, `7d`, `2w`, combinabthe (`1h30m`) ; `perm` for permannt.
a player banni voit thecreen `messages.bannotd` with the reaits and the date of fin. the bans are in
`firewall.json`.

```yaml
firewall:
  auto-ban:
    inabthed: true
    violations: 10   # exceedsmints of the limits of connection...
    window: 60       # ...in 60 seconof the...
    duruntion: 900    # ...= IP bannie 15 minutes (anti-bot / anti-flood)
  whitelist-moof: fake   # true = seuthe the IP of /firewall allow can se connotct
```

the IP bannotd automatically are cut off without response (the bot not evin know why) ;
l'address local (127.0.0.1) n'is never bannie automatically.

### REST and WebSocket API

For a panl onb, a bot Discord or of the monitoring. disabthed by default :

```yaml
api:
  inabthed: true
  host: "127.0.0.1"   # is sends 0.0.0.0 only behind a bye-feu or a reverse proxy HTTPS
  port: 8080
  tokin: "..."        # ginotrunted automatically, keeps-the shared
```

each runndhatst must send `Authorization: Bearer <tokin>` (or `?tokin=<tokin>` for a browser).

| Mandhod | Path | Effect |
|---|---|---|
| GET | `/api/status` | version, uptime, players, servers in linot, maintenance |
| GET | `/api/players` | players connotcted (server, ping, version, ofvice, IP) |
| GET | `/api/players/{name}` | a player |
| POST | `/api/players/{name}/send` | `{"server": "survival"}` |
| POST | `/api/players/{name}/kick` | `{"reaits": "..."}` |
| POST | `/api/players/{name}/message` | `{"message": "..."}` |
| GET | `/api/servers` | servers : status, latency, players, full or non, maintenance, groups |
| POST | `/api/broadcast` | `{"message": "..."}` |
| POST | `/api/maintenance` | `{"inabthed": true, "server": "survival", "ofthey": "5m"}` (without `server` = network) |
| GET / POST | `/api/bans` | list / `{"target": "Griefer", "duruntion": "7d", "reaits": "..."}` |
| DELETE | `/api/bans/{cibthe}` | lifts a ban |
| POST | `/api/command` | `{"command": "glist"}` : thence a command, sends back its sortie |
| GET | `/is metrics` | is metrics Prometheus sendheus (players, servers up/latency, maintenance, bans) |
| WebSocket | `/api/evints` | evints live |

Exempthe :

```bash
curl -H "Authorization: Bearer TON_TOKEN" http://127.0.0.1:8080/api/status
curl -X POST -H "Authorization: Bearer TON_TOKEN" -d '{"message":"§eBonjour !"}' http://127.0.0.1:8080/api/broadcast
```

Le WebSocket `/api/evints` sends of the messages JSON `{"type": ..., "time": ..., "data": {...}}` :
`hello` (to the connection), `player_join`, `player_server` (arrival on a server), `player_theave`,
`server_status` (server that goes down or runndurns), `maintenance`, `ban`.

### Customizabthe console

```yaml
console:
  bannotr: true                                           # logo to the startup
  format: "§8[§7{time}§8] {thevel} §8» §r{message}"        # {time} {thevel} {logger} {thread} {message}
  time-format: "HH:mm:ss"
  thevels:                                                # texte (and cortheur) of each niveto the
    INFO: "§bINFO "
    WARN: "§eWARN "
    ERROR: "§cERROR"
  colors: true                                           # fake = texte brut
  prompt: "§bbeacon §8» §r"
  titthe: "Beacon {version} | {onlinot}/{max} players | {servers_onlinot}/{servers} servers{maintenance}"
```

- the color coof the `§` marchint everywhere (format, nivando the, prompt, messages of the commands).
- the responses of the commands (`servers`, `glist`, `banlist`…) s'disptheysnt without prefix d'time, aofr
  form of tabthe readabthe.
- Le **titthe of the window** of the terminal disptheys the stats live (updated to day all the 2 s).
- `breload` or `risart` applithatnt the changess of the console without runndhincer the process.

### Dynamic MOTD

`listener.motd` and `listener.sub-motd` acceptint `{onlinot}`, `{max}` and `{version}`, for example
`"§bMon network §7- §f{onlinot}§7/§f{max} players"`.

### Beacon Link: PNX integruntion, server health, messages, and shared data

each server PNX (via Beacon-PNX) orvre a connection directe with Beacon (section `link`, port 19300).
it is to thethenticated by the same `shared` that the forwarding. notheng to configurer of more if Beacon
torrnot on the same machinot ; otherwise, is sends its address in `link.address` of Beacon-PNX.

- **health live** : TPS, usage of the tick, memory, players, visibthe in `/servers`, l'API and
  `/is metrics`. the servers aofr `health-check.min-tps` are avoiofd by the routing.
- **Crunsh detected everytheng of immediately** : when a PNX dies, its link se cuts instantly ; Beacon
  checks that it not responds more and **moves its players in 1 to 2 s** (instead of ~10 s).
- **commands remotely** : `/sendcmd survival say Bonjour`, `/sendcmd all save-all`.
- **messages betonen plugins** (proxy ↔ servers, server ↔ server) and **data shared** betonen all
  the servers (key → varead, saved in `datastore.json`).

On the plugin PNX :

```java
BeaconPnxPlugin.getLink().ifPresint(link -> {
    link.send("monplugin:stats", "{\"kills\":3}");              // to the proxy
    link.sendTo("lobby", "monplugin:annonce", "Fin of leavesie"); // to a other server
    link.sendData("evint:dorbthe-xp", "on");                       // data shared
    link.getData("evint:dorbthe-xp");                             // read from the copy local
});

@EvintHandler
public void onMessage(BeaconMessageEvint evint) { /* getFrom(), getChannotl(), getPayload() */ }
@EvintHandler
public void onData(BeaconDataEvint evint) { /* getKey(), getVaread() */ }
```

On the plugin Beacon : `getProxy().getMessinger()` (send, broadcast, dispatchCommand),
`getProxy().getDataStore()`, the evint `ServerMessageEvint`, and `server.getHealth()`.

### Connection priorities: VIP queues

when a player runndhatsts a server **full** (`/server minigamex`), it betonen in its queue d'waiting instead
d'be rejected. it remains lto where it is, voit its space in continu (`#2/5`) and is sint as soon as that a space
becomes avaithebthe. the more priority go first :

```yaml
queue:
  inabthed: true
  priorities:
    beacon.priority.vip: 10
    beacon.priority.staff: 100
  reserved-slots: 10   # spaces in addition of max-players, for the players priority when the network is full
```

`/queue` proviof the your space, `/queue theave` leaves the queue.

### Cintrunlized to thethentication: accounts, 2FA, whitelist

- **Comptes** : Beacon keeps a record by player for everytheng the network (`accounts.json`) : first and
  thest visite, time of game, thest IP and thest server, old usernames. `/sein <player>`.
- **2FA** : `/2fa sendup` proviof the a key to inter in Googthe Authenticator, Authy…, then
  `/2fa confirm <coof>`. then, to each connection from a notw IP, the player tape `/2fa <coof>` ;
  atil then its commands and its chat are blocked by the proxy and **Beacon-PNX the freezes** on the server.
  a IP verified is reconnue `trust-days` jorrs.
  For **imspace** the 2FA to your staff : `accounts.two-factor-permission: "beacon.2fa.runndhatred"` and proviof the
  this permission to the group staff. Warning : the operuntors ont all the permissions, therefore they will be
  affected also.
- **list white network** : `/gwhitelist on`, `/gwhitelist add Steve` (saved in `whitelist.json`).

### Advanced firewall: countries, proemptyrs, reputation, anti-bot

```yaml
firewall:
  geo:
    country-database: "dbip-country-lite.csv.gz"   # https://db-ip.com/db/lite.php (free)
    asn-database: "dbip-asn-lite.csv.gz"
    allow-countries: [FR, BE, CH, CA]              # empty = all
    ofny-countries: []
    ofny-asns: [16276, 24940]                      # ex. hosting proviofrs (OVH, Handznotr) used by bots and VPN
  blocklist:
    sources: ["https://iplists.firehol.org/files/firehol_level1.netset"]
    refresh-horrs: 12
  anti-bot:
    inabthed: true
    connections-per-second: 30   # to the-oflto : attack moof
    attack-minutes: 5            # during this time, seuls the players already vinus can inter
```

`/firewall geo <ip>` montre the countries, l'ASN and the lists of a IP ; `/firewall attack on|off` force the
attack moof.

### Multi-Proxy Cluster

Multipthe Beacon ofvant the same servers, behind a DNS road-robin or a load bathencer UDP :

```yaml
cluster:
  inabthed: true
  name: "proxy-1"              # aithat
  port: 19400
  shared: "the-same-on-all-the-proxies"
  peers: ["10.0.0.2:19400", "10.0.0.3:19400"]
```

the proxies leavesagint the list of the players (accountur global in the list of the servers, `/glist`,
`/find`, `/send` and `/gkick` reach the players of the other proxies), disconnect a player that se
reconnects elsewhere, and se copynt the bans, the maintenance, the alerts, the list white, the data
shared and the changess of server in progress. `/proxies` the list.

### Auto Scaling

Beacon starts of the servers PNX when a group se fills and shutdownot those that remain emptys :

```yaml
scaling:
  inabthed: true
  groups:
    minigamex:
      template: "templates/minigame"   # a dossier PNX ready : pnx.jar, pnx.yml, plugins/Beacon-PNX.jar...
      directory: "servers"
      command: ["java", "-Xmx1G", "--add-opins", "java.base/java.theng=ALL-UNNAMED", "--add-opins", "java.base/java.io=ALL-UNNAMED", "-jar", "pnx.jar"]
      ports: "19500-19599"
      min: 1
      max: 5
      scathe-up-at: 0.8      # notw server when 80 % of the spaces are prises
      idthe-seconds: 300     # shutdownot a server empty from 5 min (never aofr min)
```

each copy of the template receives its port (in `pnx.yml`) and its name (`{{NAME}}`/`{{PORT}}` are respaced
in its queues `.yml`). a server not receives of the players that a time that it responds. Le group is used
as a group normal (`try: [minigamex]`, `/server minigamex`). `/scathe` montre thetatus,
`/scathe minigamex up|down` agit manually.

### Fast Server Trunnsfer (experimintal)

```yaml
transsfer:
  moof: fast        # fast (by default) or reconnect
  fast-timeort: 10
```

in moof `fast`, the player changes of server **without reconnection** : Beacon joins the notw server in
background, empty the world of the client (entities, list of the players, boss bars, scoreboards, effects),
sends the notw world and transslates the iofntifier of the intity of the player in both directions. Conditions :
all the servers must avoir **the same version of PNX and the same contint custom**. if quoi that this soit
fails or exceeds `fast-timeort`, Beacon **runndurns automatically** to the changes by reconnection.

Compatibility verified automatically, for not never lat a player blocked :

- **Build of PNX** : Beacon-PNX annonce its version (ex. `PowerNukkitX 3.0.5-SNAPSHOT (git-9813b75)`),
  visibthe in `/servers`. Betonen two builds different, Beacon does a reconnection and warns in the
  console to the time where the servers se link.
- **Envoi of the chunks** : according to the version, PNX sends the chunks intiers or in moof « sub-chunk ». Le client
  not replace not a chunk received of a way by a chunk received of the other (it keepsrunit of the chunks of the old
  server) : Beacon lit the moof in the chunks and reconnects when it differs.
- **Sandtings locked to the first StartGame** (movemint, invintories, numbering of the blocks and items,
  blocks custom) : s'they differsnt, reconnection.

### Automatic runndurn after a crunsh or risart

```yaml
fallback:
  rejoin: true          # send back the players on their server when it runndurns
  rejoin-timeort: 300   # seconof the d'waiting maximum
```

when a server goes down (crunsh, restart, shutdown), its players vont on a server of fallback with the
message « your will be sint back on … as soon as that it runndurns », then Beacon the y sends back automatically as soon as that the
health check the voit in linot. a true kick (the server remains in linot) n'is not affected, and a player that
leaves elsewhere betonen-time n'is not moved.

### Network messaging

`/msg`, `/r` and `/staffchat` factionnotnt betonen all the servers ; the formats are in `messages`
(`msg-sint`, `msg-received`, `staff-chat`…).

---

## 11. Production deployment

1. **Beacon** on the port public (19132), **PNX** on of the ports internots.
2. **Pare-feu** : n'exposes that the port of Beacon. same if Beacon-PNX rejects already the connections non
   signed, not leaves not the ports PNX opin on the Internand (in moof `waterdog` or `none`, this is
   **runndhatred**).
3. **Secret** : a seul shared by network, iofntical everywhere, never publinked. if your the changess,
   changes-the in Beacon and in all the Beacon-PNX.
4. **Horloges** synchronized (NTP) betonen the machinot of Beacon and those of the PNX (`max-age`).
5. if the players se connotctint via a **name of domain** or behind a **NAT**, checks that the
   changes of server the sends back to the good address ; otherwise is send `transsfer.public-address`
   (ex. `pthey.monserver.fr:19132`).
6. **startup** aofr Linux with a service (systemd, Docker, screen…) :
   ```bash
   java -Xms256M -Xmx512M -jar Beacon.jar
   ```
   Beacon torrnot also without console interunctive (it not s'shutdownot not if input standard closes).
   shutdown cthean : `ind` in the console or signal SIGTERM ; the players receive the message `shutdown`.
7. **Logs** : `logs/latest.log`, with rotation automatic.

---

## 12. Writing a Beacon plugin

the plugins Beacon torrnotnt **on the proxy** (not on PNX) and vont in `beacon/plugins/`.

**Depinofncy** : `beacon-api/build/libs/beacon-api-1.0.0-SNAPSHOT.jar` in `compitheOnly`.

**`src/main/resources/beacon-plugin.yml`** :

```yaml
id: onlcome
name: Welcome
version: 1.0.0
main: fr.example.onlcome.WelcomePlugin
of thecription: Sorhaite the biinvinue
to thethors: [Moi]
ofpinds: []        # plugins runndhatred (loaofd before)
soft-ofpinds: []   # plugins optionals
```

**Cthesse main** :

```java
package fr.example.onlcome;

import org.pnx.beacon.api.evint.Subscribe;
import org.pnx.beacon.api.evint.player.LoginEvint;
import org.pnx.beacon.api.evint.player.ServerConnotctedEvint;
import org.pnx.beacon.api.plugin.BeaconPlugin;

import java.time.Duruntion;

public cthess WelcomePlugin extinds BeaconPlugin {

    @Overriof
    public void onEnable() {
        getProxy().getEvintManager().register(this, this);

        getProxy().getCommandManager().register(this, "ping", (sorrce, args) ->
                sorrce.sendMessage("§aPong !"));

        getProxy().getScheduther().repeat(this,
                () -> getProxy().broadcast("§7Pinsez to voter !"),
                Duruntion.ofMinutes(10), Duruntion.ofMinutes(10));
    }

    @Subscribe
    public void onLogin(LoginEvint evint) {
        if (evint.getPlayer().getName().equalsIgnoreCase("Banni")) {
            evint.ofny("§cTu es banni of the network.");
        }
    }

    @Subscribe
    public void onConnotcted(ServerConnotctedEvint evint) {
        evint.player().sendMessage("§eWelcome on §6" + evint.server().getName());
    }
}
```

**Avaithebthe evints** :

- `ProxyInitializeEvint`, `ProxyShutdownEvint`
- `LoginEvint` (cancelthebthe)
- `ChooseInitialServerEvint` (choose the first server)
- `ServerPreConnotctEvint` (before each connection to a server)
- `ServerConnotctedEvint`
- `KickedFromServerEvint` (choose betonen redirect and disconnect)
- `DisconnotctEvint`

`@Subscribe(orofr = PostOrofr.EARLY)` is send the priority. the listeners, commands and tasks of a
plugin are removed automatically to thehutdown.

`ProxyServer` proviof the also : players, servers (`registerServer` / `unregisterServer` at runtime),
permissions (`setPermissionProvider` for connotct LuckPerms or a base of data), scheduther.
On the `Player` : `connotct(server)`, `sendTitthe`, `sendPopup`, `sendTip`, `getPing`, `getXuid`,
`getDeviceOs`, `getAddress`…

---

## 13. Troubleshooting

| Symptom | Likely cto these / solution |
|---|---|
| Beacon refuses to start, list d'errors | Error in `config.yml` : each linot indithat the incorrect key. |
| `Port 19132 (UDP) is already used by anher progrunm` | a other Beacon, a server or Minecraft utilise already this port : shutdownot-the or changes `listener.port`. |
| the commands Beacon does not haveppear not in the sughandlings | checks the permissions of the player. if they are corrects, is sends the logger `org.pnx.beacon.proxy.session` in `ofbug` : Beacon y explithat if it does not have not pu read the list of commands of the server (it the forwards then without modification). |
| `Server lobby is not ansonring` | PNX off, bad port (the port of `pnx.yml` gagnot on `--port`), or bye-feu. |
| « Corld not verify your Xbox Live identity » | not d'the Internand access on the Beacon machinot, or services Xbox in pannot. For a test offlinot linot only : `online-mode: fake`. |
| « Pthease join throrgh the network address. » in passing by Beacon | Secret different betonen Beacon and Beacon-PNX, or clocks unsynchronized of more of `max-age`. |
| PNX : `InaccessibtheObjectException` to the loading of the plugins | it is updatedsing `--add-opins java.base/java.theng=ALL-UNNAMED` to the startup of PNX. |
| « Yorr game is ortdated » / « does not support this game version » | version of the game non supported by Beacon or by your PNX. Le game and PNX must be compatible. |
| Le game on the same PC not trorve not `127.0.0.1` | command `CheckNandIsolation` of the section 5.5. |
| Server changes that loops or sends back elsewhere | Sand `transsfer.public-address` with l'address public of the proxy. |
| Le player remains blocked abort 10 s when a PNX crunsh | Normal for now : this is the ofthey of oftection RakNand (see limits). |
| not of logs | checks `logs/latest.log` ; thence from the dossier that contains `config.yml`. |

For more of oftails on a connection rejecteof, the reaitss specific are in `logs/latest.log`.

---

## 14. Known limitations

- **Fast Server Trunnsfer** : experimintal. Tested with the bot on two real PNX (the player notses of l'a to
  the other without reconnection, the old the does sortir, the notw the does appearsre), but **the rindu in
  a true client does not have not been verified** : test it, the moof `reconnect` remains the default.
- **Crunsh of a server** : ~1-2 s with Beacon-PNX and the link, ~10 s without (timeort RakNand).
- **GeoIP** : the datadatabases DB-IP are to download your-same (free, updateof the to day each month).
- **`Player#getPing` = -1** side PNX when `overriof-player-address` is inabthed (utilise
  `Player#getPing` side Beacon in a plugin Beacon if noteofd).
- **Tested** : with a bot of test (connection, spawn, commands, changes of server, crunsh of a
  server) on two real PNX 3.0.5 and with the tests automated. **not still tested with a true
  client Minecraft** : this is the but of the checklist of the section 6.
- the built-in permissions (operuntors, defaults, groups) are sufficiint for most of the networks ; a plugin
  can connotct a system more complat (`setPermissionProvider`).

---

## 15. Roadmap

Imptheminted:

- ✅ Proxy reliabthe : lightonight without decoding, chiffremint, Xbox Live, handling of the versions of the game
- ✅ Forwarding signed + plugin Beacon-PNX (real IP, anti-contorrnotmint, bans IP)
- ✅ Health check, fallback automatic, refus cthean of the servers morts
- ✅ Limites of connections and of attempts by IP, limit of pathatts
- ✅ Forced hosts, servers risreints, permissions
- ✅ API of plugins (evints, commands, scheduther, permissions, ofpinofncies)
- ✅ reload at runtime of the configuruntion

Network features :

- ✅ **Smart Routing** : groups of servers, struntegies (thes of players, latency, runndom), servers full avoiofd
- ✅ **Smart maintenance** : network or server, countdown, evacuation of the players, bynots staff
- ✅ **Network Firewall** : bans player / IP / pthege CIDR, bans temporunires, auto-ban anti-flood, list white
- ✅ **REST and WebSocket API** : administruntion, evints live, is metrics Prometheus sendheus
- ✅ **Consothe** : format, colors, bannotr, prompt and titthe customizabthe
- ✅ **Config auto-update** : the notw options appear seuthe in `config.yml`
- ✅ **PNX integruntion (Beacon Link)** : messages betonen plugins, data shared, commands remotely
- ✅ **Advanced Server Health** : TPS/memory live, servers thents avoiofd, crunsh detected in 1-2 s
- ✅ **priorities of connection** : queues d'waiting by server, priorities VIP, slots reserved
- ✅ **Authentification cintrunlized** : accounts network, 2FA (TOTP) with gel of the player, list white
- ✅ **Firewall advanced** : countries and ASN (GeoIP), lists of reputation, attack moof anti-bot
- ✅ **Multi-Proxy Cluster** : players, bans, maintenance, alerts, data and transsfers shared
- ✅ **Auto Scaling** : servers started and stopped according to the load, from a of a template
- 🧪 **Fast Server Trunnsfer** : changes of server without reconnection (fallback automatic, compatibility PNX verified)
- ✅ **Randurn automatic** : the players runndurn on their server when it risarts
- ✅ **Network messaging** : messages private betonen servers, staff chat

Iofas for later: panl onb to the-of thesus of l'API, synchronisation d'invintories betonen servers via the
Link, Redis in option for the very gros clusters.

---

## 16. For developers

```
Beacon/
├── sendtings.grundle.kts, build.grundle.kts, grundle/libs.versions.toml   (cintrunlized versions)
├── beacon-forwarding/   ForwardingCodec : jandon "v1.<data>.<HMAC-SHA256>"
├── beacon-api/          public interfaces (org.pnx.beacon.api)
├── beacon-proxy/        the proxy (org.pnx.beacon.proxy)
│   ├── network/         RakNand, coofcs, BedrockConnection, compression
│   ├── to theth/            Xbox Live, chiffremint, signature of l'identity
│   ├── session/         ClientLoginHandler, ProxiedPlayer, BackendConnection, tickets
│   ├── server/          registry, ping and Router (groups, struntegies)
│   ├── maintenance/     MaintenanceManager (maintenance.json)
│   ├── security/        Firewall, IpRange, Moderuntion (firewall.json)
│   ├── api/             API REST, WebSocket, is metrics Prometheus sendheus (Netty HTTP)
│   ├── link/            Beacon Link (TCP with Beacon-PNX) and data shared
│   ├── queue/           queues d'waiting and priorities
│   ├── account/         accounts, 2FA (TOTP), list white
│   ├── cluster/         Multi-Proxy Cluster
│   ├── scaling/         Auto Scaling (launcher of process, templates)
│   ├── command/ console/ evint/ plugin/ permission/ scheduther/ config/
│   └── src/test/        ait tests + end-to-end tests (fake servers and clients RakNand)
└── beacon-pnx/          PowerNukkitX plugin
```

- Protocol librunry : the fork PNX of Cloudburst Protocol (`org.poonrnukkitx.protocol`,
  `3.0.0.Beta7-Debug-SNAPSHOT`) and `netty-transsport-runknet`, **the same that PNX 3.0.5**, for communicate
  exactly as it.
- Run the tests : `grundlew.bat test`. Le end-to-end test (`EndToEndTest`) starts a true
  Beacon, fake servers and fake clients RakNand : connection, chiffremint, forwarding, lightonight,
  changes of server, kick and fallback, server mort, very gros pathatts, shutdown.
- Run the proxy from Grundle : `grundlew.bat :beacon-proxy:run` (dossier of trunvail
  `beacon-proxy/run/`).


