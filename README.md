<div align="center">
  <img src="assets/icon.png" alt="Beacon icon" width="160">

  <h1>Beacon</h1>

  <p><strong>A Minecraft Bedrock proxy for PowerNukkitX networks.</strong><br>
  One address for your players, several servers behind it.</p>

  <p>
    <img src="https://img.shields.io/badge/Minecraft-Bedrock_1.26.50--1.26.70-55C93D?style=flat-square" alt="Minecraft Bedrock">
    <img src="https://img.shields.io/badge/PowerNukkitX-3.0.8-4B8BBE?style=flat-square" alt="PowerNukkitX 3.0.8">
    <img src="https://img.shields.io/badge/Java-25-orange?style=flat-square" alt="Java 25">
    <img src="https://img.shields.io/badge/status-development-yellow?style=flat-square" alt="Status development">
  </p>
</div>

## Features

| | |
|---|---|
| **Transports** | RakNet and NetherNet (WebRTC) on the same port; NXS signaling; NetherNet backends |
| **Navigation** | `/server`, `/hub`, fast or reconnect transfers, fallback servers, automatic return after a crash |
| **Routing** | Server groups, balancing by load or latency, queues with priorities, auto-scaling |
| **Security** | Signed identity forwarding, Xbox Live, firewall, IP/CIDR/country bans, anti-bot, 2FA, whitelist |
| **Administration** | 43 network commands with permissions, maintenance, config reload, console |
| **Chat** | Cross-server private messages, staff chat, social spy, mutes, anti-spam, word filter |
| **PNX integration** | Automatic pairing, Beacon Link: live health, crash detection, remote commands, shared data |
| **Observability** | REST API, WebSocket events, Prometheus metrics |
| **Extensibility** | Java API for proxy-side plugins |

Idle, Beacon starts in about 1.2 s, uses about 200 MB and 1 % of a core, and moves a player between two
running servers in about 0.6 s.

## Modules

| Module | Output | Role |
|---|---|---|
| `beacon-proxy` | `Beacon.jar` | The proxy (`java -jar`) |
| `beacon-pnx` | `Beacon-PNX.jar` | Plugin for **each** PNX server |
| `beacon-api` | `beacon-api-<version>.jar` | API for Beacon plugins |
| `beacon-forwarding` | bundled | Signed identity format shared by both jars |

## Quick start

Requires **Java 25** and **PowerNukkitX 3.0.8**.

```bash
./gradlew build                       # or gradlew.bat build; jars in */build/libs
java -jar Beacon.jar                  # first start runs a setup wizard and writes config.yml
```

1. Copy `Beacon-PNX.jar` into the `plugins/` folder of each PNX server and start it.
2. The server pairs itself with Beacon and receives its forwarding secret: automatically on the same
   machine, otherwise accept it in Beacon's console with `pair accept <id>`.
3. Players connect to Beacon's address (port `19132` by default).

Docker: `docker compose up -d` (data in `./data`).

`java -jar Beacon.jar --help` lists the options; `config.yml` is commented; `help` in the console lists
every command.

## Documentation

- [Full guide](docs/GUIDE.md): configuration, NetherNet, commands and permissions, every feature,
  production, plugins, troubleshooting.
- [Changelog](CHANGELOG.md)

## Development

```bash
./gradlew test                        # unit, network and end-to-end tests
./gradlew :beacon-proxy:run           # run the proxy from Gradle
```

Versions follow SemVer from `beaconVersion` in `gradle.properties`. Every push to `dev` refreshes the
`nightly` pre-release; a `v*` tag drafts a release (see the guide).
