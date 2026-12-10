## Beacon {{VERSION}}

Bedrock proxy built for PowerNukkitX, compatible with other Bedrock server software.

| | |
|---|---|
| Java | {{JAVA}} |
| Supported clients | {{BEDROCK}} |
| Transports | RakNet and NetherNet (WebRTC): built-in signaling, NXS or hybrid |
| Previous release | {{PREVIOUS_TAG}} |

### Downloads

| File | Goes in |
|---|---|
| `Beacon.jar` | the proxy folder: `java -jar Beacon.jar` |
| `Beacon-PNX.jar` | `plugins/` of every PowerNukkitX server behind Beacon |
| `beacon-api-{{VERSION}}.jar` | compile-only dependency for Beacon plugins |
| `SHA256SUMS` | checksums of the files above: `sha256sum -c SHA256SUMS` |

### Upgrading

1. Stop Beacon (`end`), replace `Beacon.jar`, update `Beacon-PNX.jar` on every server.
2. Start Beacon: new `config.yml` sections are appended automatically, the old file is kept as `config.yml.bak`.
3. Keep `nethernet-identity.pem` and the `nethernet/` folder: players pin the identity key, and the NXS registration lives there.

<!-- Highlights: replace this comment with the 2-3 changes worth reading before the full list, or delete it. -->

---

