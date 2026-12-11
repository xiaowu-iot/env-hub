[简体中文](../architecture.md) | English

# Architecture

## 1. Scope

env-hub is an HJ 212 environmental monitoring device platform. It covers only the common part of a device platform: **connecting devices, seeing the data, sending commands and sharing the data**. Regulatory workflows (dispatching, review, assessment reports, rankings…) are not part of it; downstream systems get the data through HJ 212 forwarding, data push, the open API or MCP.

| Need | Module |
|---|---|
| Units connect and are recognized | Access: HJ 212 server, sessions, version detection, encryption and keys, network activation |
| Data is visible and trustworthy | Data: storage, live board, trends, data completeness (Annex G), emissions (Annex D) |
| Commands get through | Commands: commands available per version, tracked from 9011 through data to 9012, backfill of missing data |
| Problems get noticed | Alarms: exceedance, offline, abnormal flags, constant value, jump, missing data, key expiring, forwarding down; notifications |
| Data goes to other systems | Integration: forwarding to upper HJ 212 platforms, Webhook / MQTT / Kafka push, open API |
| Less manual work | AI: frame explanation, access diagnosis, data anomaly analysis, platform assistant, ops patrol, MCP Server |
| Deliverable to customers | Organizations and data scopes, audit, Chinese and English, one jar / Docker |

## 2. Overview

```mermaid
flowchart LR
    D["Data acquisition units<br/>HJ 212 2005 / 2017 / 2025"] -- "TCP (SM4 optional on 2025)" --> A

    subgraph S["env-hub (one jar, roles)"]
        A["access<br/>sessions, versions, encryption, activation,<br/>command tracking, backfill"]
        B(["EventBus"])
        P["platform<br/>ledger, data, completeness, alarms, notifications,<br/>permissions, monitoring, AI"]
        X["integration<br/>HJ 212 forwarding, push"]
        A --> B --> P
        B --> X
        P -- "CommandGateway" --> A
    end

    P --> W["Browser"]
    X -- "HJ 212 (as-is / rebuilt / re-encrypted)" --> U["Upper HJ 212 platforms"]
    X --> O["Webhook / MQTT / Kafka"]
    P -.open API / MCP.-> AG["Business systems, external agents"]
```

Key design decisions:

1. **A separate protocol library, pinned.** HJ 212 encoding, decoding, encryption and split packets live in protocol-hj212 of [iot-protocols](https://github.com/xiaowu-iot/iot-protocols). The platform depends only on a released version (`iot-protocols.version` in the root pom), never a snapshot.
2. **A bus between access and business logic.** The access layer only receives, decodes and replies; decoded data goes onto the `EventBus` as events. Storage, alarms, forwarding, push and WebSocket each subscribe with their own queue, so a slow consumer never holds up device access.
3. **Reply in the sender's version, command in the unit's version.** With three versions mixed, the platform answers 9013 / 9014 in the version found in each frame's Flag and builds commands in the version recorded in the ledger. The command list is filtered by version (3014, 3016 and 3017, which exist only in 2017, are not offered to 2025 units; 1001, 1002, 1014, 2013, 2052, 2062, 2111 and others, which exist only in 2025, are not offered to 2017 units).
4. **Encryption decided by the ledger.** The platform does not guess whether a frame is encrypted by trying the plaintext CRC first (the HJ 212 CRC has only 256 possible values, so that misfires). It follows the encryption requirement registered for the unit, and tries both the old and the new key during rotation.
5. **Push is a first-class citizen.** HJ 212 forwarding and data push subscribe to the bus directly, with their own queues, retries, circuit breakers, dead letters and logs; they are not an add-on to alarm notifications.
6. **One jar, roles reserved.** `eh.roles` accepts `access`, `platform` and `integration`, empty meaning all; AI follows platform. This version officially supports a single node: all roles in one process with an in-process event bus. Split-role and multi-node deployment are planned, see [deployment](deployment.md).

## 3. Processing a frame

```mermaid
flowchart TD
    R["Byte stream"] --> F["Framing: ## + length (UTF-8 bytes) + tail"]
    F --> K{"Unit registered<br/>as encrypted?"}
    K -- yes --> DEC["SM4-decrypt CP (old and new key during rotation)"] --> C
    K -- no --> C["CRC check"]
    C -- bad --> E1["Dropped, counted, visible in the frame monitor"]
    C -- ok --> V["Version: from Flag, otherwise from the MN length"]
    V --> AUTH{"MN registered?<br/>PW correct?"}
    AUTH -- "empty MN and CN=1001" --> ACT["Pending activation; 1002 sent after an administrator assigns an MN"]
    AUTH -- unregistered --> UNK["Policy: auto-register / hold for review / reject"]
    AUTH -- ok --> ROUTE["Route by CN: data / command replies / interaction / field device info"]
    ROUTE --> ACK["9013 / 9014 in the sender's version (when requested)"]
    ROUTE --> BUS["Events onto the bus"]
```

- **Split packets** are grouped by MN + CN + PNUM + DataTime. Each packet can be stored on its own; PNUM / PNO only tell whether all have arrived (in the examples of both standard versions every packet has a new QN).
- **Refill**: data with RF=1 is flagged on storage, does not raise real-time alarms, and keeps the flag when forwarded or pushed.
- **DataTime**: the start of the period for minute, hourly and daily data; the sampling time for real-time data.
- **Data flags** are read per version: B means a communication fault in 2017 but a banked boiler in 2025.

## 4. Events

| Event | Code | Content |
|---|---|---|
| Online / offline | `session.online` / `session.offline` | MN, remote address, version, encrypted or not |
| Real-time data | `data.rtd` | 2011: factor → field → value, DataTime, RF |
| Statistics | `data.stat` | minute 2051, hourly 2061, daily 2031; whether it answers a backfill request |
| Other data | `data.other` | 2013, 2021, 2041, 2052, 2062, 2081, 2111 and more |
| Field device info | `site.info` | 3020 logs / states / parameters, 3019 unique device IDs |
| Commands | `command.update` | Command record state changes |
| Unregistered / activation | `device.pending` / `activation.request` | Unregistered units, 2025 activation requests (1001) |
| Keys | `key` | 1014 requests, rotation done, expiring soon, decryption failures |
| Raw frames | `raw` | Only while the frame monitor or a capture is on |
| Alarms | `alarm.raised` / `alarm.updated` / `alarm.closed` | Raised, updated (including recovery), closed |

The event codes are also the type names used in data push subscriptions, see [data push](push.md).

## 5. Roles

| Role | Content | Port (default) |
|---|---|---|
| `access` | HJ 212 access, command gateway, sending backfill requests | 9212 |
| `platform` | Web console, API, WebSocket, storage, completeness and emissions, alarms, notifications, open API, AI, MCP | 8087 |
| `integration` | HJ 212 forwarding, data push | Outbound only, no listener |

In this version the three roles run in the same process. The interfaces are designed for cross-process use (next section); split-role and multi-node deployment wait for cross-process implementations of the event bus and command gateway.

## 6. Interfaces between modules

Everything that would cross process boundaries is an interface in core; the current implementations are in-process:

| Interface | Purpose | Current implementation |
|---|---|---|
| `EventBus` | Distributes uplink data, session, command and alarm events | In-process bounded queues (`LocalEventBus`), partitioned by MN to keep each unit in order |
| `SessionRegistry` | MN → connections; several connections per MN are allowed (multiple links, overlapping reconnects) | Memory |
| `DeviceDirectory` | Unit records by MN: version, password, encryption requirement | Database + cache |
| `CommandGateway` | Sends commands and tracks 9011 → data → 9012 | Writes to the connection on this node |
| `KeyVault` | Stores unit keys and access passwords encrypted | Local master key file + AES-GCM |
| `FileStore` | Exports and other files | Local directory |

## 7. Storage

| Data | Shape | Storage |
|---|---|---|
| Ledger, users, alarms, rules, forwarding and push settings | Small, relational, transactional | H2 (out of the box) / MySQL 8, schema managed by Flyway |
| Real-time data | Large; one row per frame, factors as JSON | Monthly tables, kept 90 days by default |
| Minute data | One row per factor | Monthly tables, kept 400 days by default |
| Hourly and daily data | One row per factor; overwrites by backfill keep a revision record | Kept |
| Completeness and emissions | Hourly and daily results | `eh_validity_hour`, `eh_emission_hour`, `eh_emission_day` |
| Raw frames | For troubleshooting | Last 200 frames per unit in memory; temporary captures in the database, kept 24 hours by default |
| Unit keys, access passwords, model keys, push secrets | Sensitive | Encrypted before storage; the UI shows fingerprints only |

Rough volume: 1,000 units with 8 factors each and real-time data every 30 seconds produce about 2.88 million real-time frames, 11.5 million minute values and 190,000 hourly values a day. That is why real-time data is stored per frame and statistics per factor.

## 8. Technology

| Item | Choice |
|---|---|
| Protocol library | iot-protocols protocol-hj212 (Java 8 + Netty 4.1, no Spring, usable on its own) |
| Server | JDK 21 + Spring Boot 4.2, virtual threads |
| Database | H2 / MySQL 8 + Flyway |
| Web UI | Vite + Vue 3 + TypeScript + Element Plus + ECharts + Leaflet, packed into the jar for release |
| i18n | vue-i18n + Spring MessageSource, UI and API messages in Chinese and English |
