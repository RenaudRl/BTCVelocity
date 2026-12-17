# 🌌 BTC Velocity — High-Performance Minecraft Proxy

![Banner](https://img.shields.io/badge/Minecraft-26.3_to_26.4.1-blue?style=for-the-badge&logo=minecraft)
![Java](https://img.shields.io/badge/Java-25-orange?style=for-the-badge&logo=openjdk)
![Status](https://img.shields.io/badge/Status-Active_development-yellow?style=for-the-badge)
![License](https://img.shields.io/badge/License-GPLv3-blue.svg?style=for-the-badge)

> [!IMPORTANT]
> **BTC Velocity** is a custom, high-performance fork of [Velocity-CTD](https://github.com/GemstoneGG/Velocity-CTD), purpose-built for the **Born to Craft** Minecraft network, kept in sync with PaperMC Velocity **4.4.1**. The proxy accepts clients from **Minecraft 26.3** (protocol 777) to **26.4.1** (protocol 779); the BTC backends stay on 26.3. Runs on **Java 25**.

A Velocity proxy fork with what a large network needs built in: an **anti-bot / anti-VPN admission
shield**, alt-account detection, native permissions (no LuckPerms), multi-proxy clustering over
Redis/Valkey, graceful proxy drain, **CloudNet** service discovery with on-demand server wake-up,
and Geyser/Floodgate (Bedrock) support. Pairs with the [BTC-CORE](https://github.com/RenaudRl/BTC-CORE-Fork)
Paper fork through the HMAC-signed `btc:bridge` v2 protocol.

---

## ✅ Project Status

| Area | Status |
|---|---|
| **Sentinel admission shield** (datacenter/Tor lists, VPN signal, ASN, per-network rate limits, account links, online cap per address) | **Done** (Sentinel plans closed 2026-11-14): every filter held on the bench. Each filter is **off or in `observe` by default**; switching one to refusal is an operator choice. |
| **CloudNet integration** (service registry, arrival routing, limbo, on-demand wake, resource-pack deduplication) | **Done**: running on the BTC test network under CloudNet with real Java and Bedrock (Geyser 2.12) players; the two-proxy drain hand-over was validated with a real client. Builds against CloudNet RC17 and the RC18 nightly. |
| **Native permissions** | **Done** (since proxy 0.4), validated with a real client. |
| **Native Bedrock and server wake-up** (Geyser listener, Floodgate players judged on their real address, stopped CloudNet tasks started on demand) | **Done**: validated on the BTC test bench on 2026-12-09. |
| **Upstream sync** (PaperMC Velocity `dev/4.0.0`, release 4.4.1) | **Done** (proxy 0.5): Minecraft 26.4 and 26.4.1 clients, native encryption for 26.4+, Netty 4.2.22. The proxy was checked on the bench in front of two BTC-CORE 26.3 backends (status ping reports protocol 779); a 26.4 client playing on a 26.4 backend is not tested, since the network has none. |
| **Attack mode and connection filters** (known sources, client plugin-channel allow list, backend address filter) | **Done** (proxy 0.5): unit-tested, every filter is **off or in `observe` by default**. |
| **Supply chain** | Gradle dependency verification (SHA-256) on every build; PostgreSQL driver 42.7.15 (CVE fix). |

## 🚀 Architecture

```
Players → BTC Velocity (proxy) → BTC Core (backend servers)
                ↕
    Redis / Valkey / Dragonfly (pub/sub, cache, cluster sync)
                ↕
    PostgreSQL (persistent storage)
```

## ✨ What BTC Velocity Adds

Every row is a change this fork makes over its Velocity-CTD base. The **Origin** column says where
the work comes from — **BTC** means it was written here. Full attribution and the statement of
modifications required by GPLv3 §5(a) are in [NOTICE.md](NOTICE.md).

### Network and protocol

| Feature | Origin | What it does |
|---|---|---|
| Minecraft 26.3 to 26.4.1 | Velocity | Protocols 777 (26.3), 778 (26.4) and 779 (26.4.1) from upstream 4.4.1; clients older than 26.3 are refused (BTC). The status ping advertises `26.3-26.4.1`. |
| Native encryption for 26.4+ | Velocity | The 26.4 login encryption, in the Java cipher and in the native OpenSSL/macOS ciphers (rebuilt `.so`/`.dylib`). |
| `btc:bridge` protocol **v2** | BTC | Typed, versioned messages between proxy and backends. Every message carries an envelope (version, message id, source backend); `Ack`/`Nack` let the sender tell a lost request from a slow one. The sealed hierarchy has an explicit `permits` list, so a message added outside it fails to compile instead of silently decoding as unknown. Frames are HMAC-sealed and bound to the backend connection that carried them; client-originated, oversized, replayed or unsigned messages are refused, and player-scoped messages carry an origin platform checked against the live session. Validated end to end with BTC-CORE, CloudNet and a real Bedrock player. |
| Modern forwarding | Velocity | Velocity-native forwarding plus BungeeGuard. |
| Anti-decompression bomb | BTC | Compression-ratio monitoring with a ratio-check floor, and oversized packet detection. |
| Bounded PLAY queue | BTC | Outbound packets parked during a server switch are bounded by count and bytes; past the bound the connection is closed cleanly instead of growing memory. |
| Command spam guard | BTC | A client is kicked after 20 refused commands or 40 refused tab-completes (defaults). |
| Attack mode | BTC | A switch owned by the proxy that tightens the connection checks while an attack lasts, then returns to normal by itself (see [Attack mode](#attack-mode)). `attack-mode = "observe"` by default: it counts and logs, tightens nothing. |
| Client plugin-channel filter | BTC | `plugin-channel-filter` (`observe` by default) judges the channel of every plugin message a client sends against `plugin-channel-allowed` (default `minecraft:*`, `floodgate:*`, `geyser:*`; no `btc:*`, a client must not write on a `btc:` channel). `enforce` drops the message and keeps the connection open. |
| Backend address filter | BTC | `backend-address-filter` (`observe` by default) judges backends registered at run time (CloudNet registry) against `backend-allowed-networks` (empty by default = everything accepted); `enforce` with an empty list is refused at startup. |
| Handshake and rate guards | BTC | Optional, all off by default: `handshake-host-filter` (`off`/`observe`/`enforce` against `handshake-allowed-hosts`), `connection-rate-limit` (per source, per `connection-rate-window-ms`), `handshake-timeout-ms` (slow-loris deadline). |
| Packet bounds | BTC | String and VarInt arrays read from a packet are capped at 65 536 entries (no key); a frame rejected for trailing bytes releases its buffer; login names with control characters are refused. |
| Legacy ping | Velocity / BTC | A modern frame whose length starts with `0xFE` is no longer read as a 1.6 ping (upstream PR #1908); `FE` / `FE 01` get a 100 ms grace period so a fragmented modern frame is not misread. |
| Proxy HTTP client | BTC | The proxy-wide `HttpClient` runs on its own threads, no longer on the Netty event loops. |
| Transfers | Velocity | The transfer host is sent as given, with no reverse DNS lookup. |
| Metrics | BTC | `/metrics` adds `btc_proxy_drain_transferred` (players handed over by the current drain) and `btc_proxy_attack_mode` (0 normal, 1 on but observed, 2 on and tightening); every `btc_proxy_admission_total` result is exported from the start. Served only when `observability.prometheus-enabled = true`, on a loopback `prometheus-bind` (`127.0.0.1:9225`). |

### Proxy plugins (shipped as modules of this repository)

| Module | What it does |
|---|---|
| [`admission-shield`](admission-shield/README.md) | Sentinel admission shield: refuses datacenter and Tor addresses (X4BNet, FireHOL lists kept on the proxy — no player address leaves it), signals known VPNs without refusing them, ASN deny list, per-network rate limit, **account links** (strong / weak / household) to catch ban evasion without hurting siblings, optional cap of accounts online per address. Floodgate players are judged on their real address. Staff: `/admission why\|status\|alts\|household\|forget`. |
| [`arrival-router`](arrival-router/README.md) | Picks the arrival server and the fallback after a kick (least populated), for servers registered at runtime that `try` cannot name; limbo when no destination exists, maintenance switch. |
| [`cloudnet-registry`](cloudnet-registry/README.md) | Keeps the proxy's server list in sync with running CloudNet services; replaces the CloudNet bridge on the proxy, without its blocking lookups and forced redirects. |
| [`cloudnet-wake`](cloudnet-wake/README.md) | `/server <task>` on a stopped CloudNet task parks the player in the limbo, starts the task once (deduplicated) and sends everyone waiting when it is up. |
| [`client-policy`](client-policy/README.md) | Minimap consent (Xaero, VoxelMap) per backend, client brand/channel journal, optional mod deny list (`dry-run` by default). |
| `pack-policy` | Takes every resource pack off a player who enters a backend declared pack-less (exact name or `prefix*`), so a server without the custom-block plugin is not painted with another server's pack. |
| `platform-resolver` | Tells Java from Bedrock (Floodgate) for the other modules and the `btc:bridge` platform check. |

### Permissions — native, LuckPerms removed

LuckPerms is no longer used anywhere on the BTC network. The `luckperms-integration` module and the
jar it embedded in the shadow JAR are gone.

| Piece | What it does |
|---|---|
| `NativePermissionEvaluator` | Wildcard resolution and inheritance, evaluated against an immutable snapshot — safe to read from any Netty thread. |
| `NativePermissionService` / `NativePermissionSnapshot` | Reads the Typewriter PermissionsExtension tables (`btc_permissions_players`, `btc_permissions_groups`) from PostgreSQL, read-only; Valkey invalidations (`btc:permissions:<network>`) evict the local cache. |
| `NativePermissionResolverProvider` | Discovered through `META-INF/services`. The shadow JAR now calls `mergeServiceFiles()` — without it the last service file wins and the resolver is never found. |

**Behaviour** (since proxy 0.4, validated with a real client on the BTC test network):

- **Off by default.** Enabled with `-Dbtc.permissions.enabled=true`, configured by `btc-permissions.properties`
  next to the jar (`jdbc-url`, `username`, `password`, `network-id`, `server-id`, `table-prefix`, `valkey-uri`).
  `password` and `valkey-uri` accept `${env:NAME}`; an unset or empty variable is an error, never an empty secret.
  A `jdbc-url` carrying `password=`, `readOnlyMode=`, `options=` or `socketTimeout=` is refused.
- **Same decisions as the extension.** The group catalog wins over the copy embedded in the player's row;
  shared test vectors (`permission-ranking-vectors.json`) are played by both the proxy and the extension.
- **Constant context** `network=<id>`, `server=proxy`: a node scoped to `server=lobby` never applies on the proxy,
  even while the player is on the lobby.
- **Login never refused.** The snapshot is preloaded at authentication; the login waits at most 3 s, without blocking
  a Netty thread. Past that the player enters with no rights and the snapshot applies on arrival.
- **A revocation is never lost.** Per-player revision floor and catalog epoch (a stale read cannot reinstall a
  revoked right); a stale catalog grants nothing; after a Valkey reconnection the cache is reloaded once the
  server confirms the resubscription, and a deaf bus is retried every 5 s while the cache is reloaded.
- **Fails closed.** With the flag set, an invalid configuration denies everything and logs an ERROR — the proxy never
  falls back to Velocity's defaults, which answer `UNDEFINED` (treated as allowed by `/server`).
- **Uncovered nodes stay `UNDEFINED`**, so commands with no permission set behave exactly as in Velocity.
- **Least privilege.** Run it with a dedicated PostgreSQL role (`SELECT` on the two tables only) and a Valkey user
  limited to `SUBSCRIBE` on the one channel — never the extension's writer account, which any proxy plugin could read.

### MOTD

| Before | Now |
|---|---|
| Two config keys (`line1-alignment`, `line2-alignment`), whole-line only | Inline `<left>` / `<center>` / `<right>` tags anywhere in the line |
| Alignment counted in characters | Counted in **pixels**, from the client font's real glyph widths (`MinecraftFontWidth`) — bold and wide glyphs no longer skew the centring |
| — | One `motd-width` key replaces both alignment keys; `MotdAlignmentMigration` converts existing configs |
| Padding leaked into the GameSpy query response | `getPlainMotd()` renders without alignment padding |

### Storage and cluster

| Feature | Origin | Notes |
|---|---|---|
| Redis / Valkey / Dragonfly | BTC | Protocol-compatible, switched with one `backend` option. Valkey for open-source purity, Dragonfly for raw single-node speed. |
| PostgreSQL | BTC | Native persistent backend on HikariCP for the native permissions snapshot. |
| Cluster sync | BTC | Multi-proxy player tracking over Redis pub/sub. |
| Queue system | BTC | Per-server connection queues with dynamic prioritisation. |

### Distribution

| | |
|---|---|
| Public API | `dev.btc.velocity:api`, published to <https://borntocraftstudio.net/repo/> |
| Repository source of truth | A separate private repository, uploaded to the site as-is (no longer `repo/` in this repository) |
| Also hosted there | `dev.btc.core:api` (BTC-CORE) and the BTC forks of PacketEvents, CraftEngine, BetterHud, BetterModel, CustomNameplates, BlueMap and MiniPlaceholders — each under its own upstream licence |

---

## 🗄️ Storage Configuration

### Redis / Valkey / Dragonfly

All three are protocol-compatible. Switch via the `backend` option:

```toml
[redis]
enabled = true
backend = "valkey"  # "redis" | "valkey" | "dragonfly"
host = "127.0.0.1"
port = 6379
username = ""
password = ""
use-ssl = false
proxy-id = "proxy-1"
```

**Recommendation**: Use **Valkey** for open-source purity, **Dragonfly** for raw single-node performance.

### PostgreSQL

Native persistent storage backend for the native BTC services:

```toml
[postgresql]
enabled = true
host = "127.0.0.1"
port = 5432
database = "btcvelocity"
username = "btcvelocity"
password = ""
use-ssl = false

# Connection pool (HikariCP)
max-pool-size = 10
min-idle = 2
connection-timeout = 5000
idle-timeout = 300000
max-lifetime = 600000
```

Or use a full JDBC URL:
```toml
jdbc-url = "jdbc:postgresql://127.0.0.1:5432/btcvelocity?ssl=false&application_name=BTCVelocity"
```

---

## 🛠️ Commands & Features

| Command | Permission | Description |
| :--- | :--- | :--- |
| `/alert` | `velocity.command.alert` | Broadcast a message to the entire network |
| `/find <player>` | `velocity.command.find` | Locate a player across the cluster |
| `/gkick <player>` | `velocity.command.gkick` | Kick a player (Redis-synced) |
| `/glist` | `velocity.command.glist` | List all players across all proxies |
| `/hub` | — | Return to the lobby server |
| `/ping` | — | View your connection latency |
| `/plist` | — | List players grouped by server |
| `/queueadmin` | `velocity.queue.admin` | Manage connection queues |
| `/server <name>` | — | Switch servers |
| `/transfer` | `velocity.command.transfer` | Move players between proxies |
| `/velocity uptime` | `velocity.command.uptime` | View proxy statistics |
| `/velocity drain [start\|cancel\|status]` | `velocity.command.drain` | Empty this proxy before a restart, without kicking anyone |
| `/velocity attackmode [on\|off\|status]` | `velocity.command.attackmode` | Switch the attack mode (tighter connection checks, `attack-*` keys) on or off by hand; it also switches on by itself and returns to normal |

### Draining a proxy

`/velocity drain start` refuses new logins at the handshake and hands connected players to a live
peer proxy with a Transfer packet (batches of 25 per second). Redis marks the proxy `draining:<id>`
so peers stop sending players to it.

- **Update the whole fleet first.** Every proxy that can receive players must run a build that knows
  the drain marker and the hand-over hold; an older peer can claim a player twice or route new
  arrivals to the draining proxy.
- Peers must set `accepts-transfers = true`. The draining proxy releases the player's Redis entry
  before the Transfer, so the peer does not see a duplicate login even with
  `kick-existing-players = false` (validated with a real client on the BTC test network).
- Players who cannot follow a Transfer stay on the proxy until it stops: clients older than 1.20.5,
  and Bedrock players. Bedrock players are only recognised when they arrive through the dedicated
  Geyser listener; Bedrock traffic routed through the Java listener is treated as Java.
- Progress is on `/metrics`: `btc_proxy_draining` (0/1) and `btc_proxy_drain_transferred` (players handed over since the drain started; kept after a cancel).

### Attack mode

A switch owned by the proxy core (`[advanced]` of `velocity.toml`). While it is on, the connection checks
tighten themselves; it returns to normal on its own. `/velocity attackmode [on|off|status]` switches it by hand.

| Key | Default | What it does |
|---|---|---|
| `attack-mode` | `"observe"` | `off` never switches (the command is refused); `observe` switches, logs and counts it but tightens **nothing**: run it first to calibrate; `enforce` tightens. |
| `attack-trigger-count` | `0` | Distinct networks (/24 IPv4, /48 IPv6) that must show a sign (`rate_limited`, `handshake_timeout`, `host_refused`) within the window. `0` = only the command switches it on; `1` is refused (one client must never trigger it). |
| `attack-trigger-window-seconds` | `10` | Window those signs are counted in. |
| `attack-duration-seconds` | `300` | How long it lasts after the last switch-on; a wave that goes on renews it. |
| `attack-handshake-timeout-ms` / `attack-login-timeout-ms` | `2000` / `10000` | Tighter handshake and login deadlines, only in `enforce`. A looser value than the usual one is ignored. |
| `attack-connection-rate-limit` | `10` | Connections per source per `connection-rate-window-ms`, only in `enforce`; `0` keeps the usual limit. |

**Known sources** (`attack-known-sources-only`, `false` by default): in `enforce`, a connection from a network with
no recent successful login is refused (`observe` only counts it). The proxy keeps the /24 or /48 **prefix**, never
the exact address, and only fills the set while the key is `true`: turn it on well before an attack. Bounds:
`attack-known-sources-max` (20000; a full set refuses new prefixes until one expires, it never evicts a live one),
`attack-known-sources-ttl-hours` (168), `attack-known-source-min-play-seconds` (300: a network is recorded only after
that play time), `attack-known-source-max-per-account` (3). The set is saved off the event loop to
`attack-known-sources-file` (`known-sources.txt`, every `attack-known-sources-save-seconds` = 300 s, readable by its owner only on POSIX file systems) and reloaded at startup.

The mode is visible on `/metrics` as `btc_proxy_attack_mode` and `btc_proxy_admission_total{result="attack_mode_started"}`.

---

## 🏗️ Building & Deployment

### Prerequisites
* **Java 25 JDK**
* **Gradle 9.9.2** (use the included wrapper: its distribution checksum is pinned)

### Build
```bash
export JAVA_HOME=/path/to/java-25
./gradlew clean build
```

The production-ready shadow JAR will be at:
`proxy/build/libs/velocity-proxy-0.5-all.jar`

Every dependency, plugin included, is checked against `gradle/verification-metadata.xml` (SHA-256), so a
build refuses an artifact that is not listed or whose sum differs. After a dependency bump, regenerate the
file with `./gradlew build shadowJar --write-verification-metadata sha256` and review the diff.
The `cloudnet-*` modules compile against `cloudnetVersion` of `gradle.properties` (`4.0.0-RC18-SNAPSHOT`,
resolved from the PaperMC Maven mirror, or from `mavenLocal` after `publishToMavenLocal` of the CloudNet fork;
`-PcloudnetVersion=4.0.0-RC17` goes back to the last release, once its artifacts are added to the verification file: only the RC18 snapshot is trusted by version).
The CloudNet artifacts are `compileOnly`: nothing of CloudNet is embedded in the jars.

### Recommended Startup Flags
```bash
java -Xms4G -Xmx4G \
  -XX:+UseZGC \
  -XX:+UseCompactObjectHeaders \
  -XX:+UseStringDeduplication \
  -jar velocity-proxy-*-all.jar
```

---

## 🔌 Using the API

The public API is published to the **BTC Studio Maven repository** as `dev.btc.velocity:api`.
Use it to build plugins/extensions against BTC Velocity (scope `provided`/`compileOnly` — the
proxy provides the classes at runtime).

### Gradle (Kotlin DSL)
```kotlin
repositories {
    maven("https://borntocraftstudio.net/repo/")
}

dependencies {
    compileOnly("dev.btc.velocity:api:0.5")
}
```

### Gradle (Groovy DSL)
```groovy
repositories {
    maven { url 'https://borntocraftstudio.net/repo/' }
}

dependencies {
    compileOnly 'dev.btc.velocity:api:0.5'
}
```

### Maven
```xml
<repositories>
    <repository>
        <id>btcstudio</id>
        <url>https://borntocraftstudio.net/repo/</url>
    </repository>
</repositories>

<dependencies>
    <dependency>
        <groupId>dev.btc.velocity</groupId>
        <artifactId>api</artifactId>
        <version>0.5</version>
        <scope>provided</scope>
    </dependency>
    <!-- Netty types of the pipeline hook (ClientChannelHook, ConnectionChannel). Gradle gets it
         from the API's module metadata (compileOnlyApi); the POM cannot express it. -->
    <dependency>
        <groupId>io.netty</groupId>
        <artifactId>netty-transport</artifactId>
        <version>4.2.22.Final</version>
        <scope>provided</scope>
    </dependency>
</dependencies>
```

- **Javadoc**: https://borntocraftstudio.net/repo/javadoc/velocity/
- The same repository also hosts the backend API `dev.btc.core:api` (BTC-CORE).
- API `0.3` moved to Adventure 5: plugins built against `0.2` must be recompiled.
- API `0.4` adds the pipeline hook below. `addClientChannelHook` / `removeClientChannelHook` are
  abstract methods of `ProxyServer`: a plugin that calls them needs a 0.4 proxy, or must check that
  the method exists before calling it (see the fallback note below).

- API `0.5` follows upstream Velocity 4.4.1, nothing of BTC's own is removed:
  - `ProtocolVersion` gains `MINECRAFT_26_4` (778) and `MINECRAFT_26_4_1` (779); `MAXIMUM_VERSION` is now 26.4.1,
    `MINIMUM_VERSION` stays 26.3. A plugin that switches over `ProtocolVersion` must handle them.
  - `KickedFromServerEvent` gets `getPlayerFriendlyKickMessage()` and a constructor that takes it; the former
    constructor is deprecated for removal.
  - The already-deprecated constructors of `PreLoginEvent`, `PlayerResourcePackStatusEvent` and `KickedFromServerEvent` are now marked `forRemoval`.
  - `LoginEvent#getServerIdHash()` returns an opaque string (javadoc only): a signed SHA-1 hex digest before 26.4, a base32hex HMAC digest
    from 26.4 on. Pass it to `hasJoined` unchanged, never parse it.
  Plugins built against `0.4` keep working on a 0.5 proxy; the 0.4 pipeline hook is unchanged.

### Pipeline hook (`ClientChannelHook`, API 0.4)

A plugin that needs the raw packets of every client (packet rewriting, resource-pack tooling) adds
its Netty handlers through the API instead of reflecting on the proxy's channel initializer:

```java
server.addClientChannelHook(this, channel -> channel.pipeline()
    .addBefore(ClientChannelHook.MINECRAFT_DECODER, "my-decoder", new MyDecoder())
    .addBefore(ClientChannelHook.MINECRAFT_ENCODER, "my-encoder", new MyEncoder()));
// later, from a PostLoginEvent: ConnectionChannel.of(player) gives the same channel
```

- Called once per new client channel, on every listener (Geyser included), from its event loop,
  after the proxy has built its pipeline and before the first byte is read. Must not block nor do
  I/O: the proxy warns when a hook takes more than 10 ms.
- **Compression**: when it turns on, the proxy inserts `compression-decoder` / `compression-encoder`
  right before the codec, i.e. between your handlers and the codec. To keep seeing uncompressed
  frames, listen to the `CompressionState` user event in an inbound handler and, on `ENABLED`, move
  your handlers back before `MINECRAFT_DECODER` / `MINECRAFT_ENCODER` (re-adding the same instance
  needs `@ChannelHandler.Sharable` handlers; otherwise add new instances).
- `channel.remoteAddress()` is the TCP peer (loopback behind Geyser or a PROXY sender), not the
  player; the connection checks may still close the channel after the hook; Floodgate adds its own
  handlers after the hooks.
- A hook that throws is logged (stack once, then a counted line every 30 s) and the handlers it
  added are removed; the connection and the other hooks go on. `plugin` must be a loaded plugin
  instance, and is named in those logs.
- Fallback for plugins that also run on other proxies: test for the method
  (`ProxyServer.class.getMethod("addClientChannelHook", Object.class, ClientChannelHook.class)`),
  not just for the class, and fall back on your own injection otherwise.

---

## 📁 Project Structure

```
BTCVelocity/
├── api/                        → Public API (compatible with velocity-api)
├── proxy/                      → Core implementation
│   ├── com.btcvelocity.proxy/  → Custom code (cluster, commands, queue, redis, storage)
│   └── com.velocitypowered.*   → Upstream Velocity code
├── native/                     → Netty native transports
├── proxy/src/main/.../permission → Native BTC permissions resolver (optional PostgreSQL/Valkey)
├── admission-shield/           → Anti-bot / anti-VPN admission shield, account links
├── arrival-router/             → Arrival and fallback routing, limbo, maintenance
├── cloudnet-registry/          → CloudNet service discovery
├── cloudnet-wake/              → On-demand wake of stopped CloudNet tasks
├── client-policy/              → Minimap consent, client brand journal, mod deny list
├── pack-policy/                → Resource-pack policy per backend
├── platform-resolver/          → Java / Bedrock (Floodgate) platform source
├── config/checkstyle/          → Code style configuration
└── Docs/                       → Reference documentation
```

---

## 📊 Dependencies

| Component | Version |
| :--- | :--- |
| Netty | 4.2.22.Final |
| Lettuce (Redis client) | 7.6.0.RELEASE |
| PostgreSQL JDBC | 42.7.15 |
| HikariCP | 6.2.1 |
| Log4j | 2.26.1 |
| jline | 4.7.1 |

---

## 📜 Credits & License

### Heritage

| Layer | Project | Licence |
|---|---|---|
| Base engine | [Velocity](https://github.com/PaperMC/Velocity) (PaperMC) | GPLv3 (proxy) / MIT (api) |
| Fork base | [Velocity-CTD](https://github.com/GemstoneGG/Velocity-CTD) by GemstoneGG | GPLv3 |
| This fork | Born To Craft Studio | GPLv3 / MIT, per module |

### Licence — per module

This repository is **not** under a single licence. Check which module you are copying from.

| Module | Licence |
|---|---|
| `proxy/`, `native/`, repository as a whole | **GPL-3.0-or-later** — [LICENSE](LICENSE) |
| `api/` | **MIT** — [api/LICENSE](api/LICENSE) |

`api/` is MIT because Velocity's API is MIT. That is what lets a third-party plugin build against
`dev.btc.velocity:api` without becoming GPL — and it also means anything placed in `api/` can be
reused, relicensed and sold by anyone. Put what you want protected by copyleft in `proxy/`.

### What that means in practice

| | |
|---|---|
| You may | Run it, modify it, redistribute it — **including commercially**. GPLv3 §4 explicitly allows charging for a copy. |
| You must | Ship the complete corresponding source under GPLv3, preserve the copyright notices, and **state that you modified it and when** (§5(a)). |
| You may not | Relicense the GPL modules under stricter terms, distribute them closed source, or strip the attribution and present this work as your own — that terminates your rights under §8. |
| Marks | **"Born To Craft", "BTC Studio", "BTC Velocity", "BTCVelocity"** and the associated logos are **not** covered by the GPL or the MIT licence. Fork the code freely, but rebrand your fork. |

Full attribution, the statement of modifications required by §5(a), and the trademark reservation
are in **[NOTICE.md](NOTICE.md)**. Read it before redistributing.

---

© 2026 Born To Craft Studio. Proxy under GPLv3, API under MIT. See [NOTICE.md](NOTICE.md).
