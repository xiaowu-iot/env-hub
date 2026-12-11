<div align="center">

# env-hub

**An open-source HJ 212 environmental monitoring device platform**

Mixed 2005 / 2017 / 2025 access → data storage and completeness → commands and backfill → alarms → forwarding to upper platforms and push → AI on duty, all in one platform

[简体中文](README.md) · [Quick start](#quick-start) · [Features](#features) · [Docs](#docs)

[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![JDK](https://img.shields.io/badge/JDK-21-orange)](#development)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6db33f)](#development)
[![HJ 212](https://img.shields.io/badge/HJ%20212-2005%20%2F%202017%20%2F%202025-0aa36b)](#highlights)
[![QQ](https://img.shields.io/badge/QQ-177183719-12B7F5?logo=tencentqq&logoColor=white)](#contact)

</div>

<p align="center"><img src="docs/images/dashboard.en.png" alt="Overview" width="100%"></p>

HJ 212 is the Chinese national standard for data transmission between pollution monitoring equipment (data acquisition units, DAUs) and monitoring platforms. env-hub connects those units, stores and checks their data, sends commands to them, and passes the data on to upper-level platforms and other systems.

## Highlights

- **Three versions on one port**: HJ/T 212-2005, HJ 212-2017 and HJ 212-2025 units connect to the same port and are told apart frame by frame; replies use the sender's version, commands are built in the unit's version, and the command list is filtered by version
- **Everything new in 2025**: SM4 encryption (length and CRC over the plaintext), key registration and automatic key rotation on 1014, expiry reminders, old and new keys both tried during rotation; network activation for units with an empty MN (1001 → administrator checks and assigns an MN → 1002); heartbeats, the RF refill flag and the new data flags
- **Forwarding to upper platforms**: one unit to one or more upper HJ 212 platforms, either passed through as-is or rebuilt (new MN and password, 2017 ↔ 2025 conversion, encrypted with the upper platform's key); backlog resent with RF=1 after an outage; history requests from the upper platform answered from the local database
- **Data push and open API**: Webhook (HMAC-signed) / MQTT / Kafka subscriptions with field templates, retries, circuit breaker, dead letters and replay by time range; a REST open API with tokens scoped to an organization, read-only or allowed to send commands
- **MCP and AI assistant**: queries and commands exposed as MCP tools for external agents; frame explanation, access diagnosis, data anomaly analysis, platform assistant and ops patrol; rules come first, so it works without a model, and every write needs human confirmation
- **Algorithms from the standard, in the open**: Annex G valid-data rules, the negative / zero value corrections of 8.1.1 / 8.2.1 and the Annex D emission calculations are all built in, with every judgment call documented
- **Ready out of the box**: one jar, runs on embedded H2 right after download, switch to MySQL 8 for production; a bundled DAU simulator lets you try everything without hardware
- **Bilingual**: UI, API messages and documentation in Chinese and English

## Screenshots

<table>
  <tr>
    <td width="50%"><img src="docs/images/realtime.en.png" alt="Real-time data"><br><p align="center">Real-time data: latest values and flags per site, limits exceeded in red</p></td>
    <td width="50%"><img src="docs/images/site-curve.en.png" alt="Trends"><br><p align="center">Site details: real-time / minute / hour / day trends with limit lines and exceedances</p></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/commands.en.png" alt="Command center"><br><p align="center">Command center: commands available for the unit's version, sent from forms and tracked end to end</p></td>
    <td width="50%"><img src="docs/images/raw-monitor.en.png" alt="Frame monitor"><br><p align="center">Frame monitor: live traffic, encrypted frames shown decrypted, click a frame to parse it</p></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/forward.en.png" alt="HJ 212 forwarding"><br><p align="center">HJ 212 forwarding: upper platform links, bindings, forwarding queue and resend</p></td>
    <td width="50%"><img src="docs/images/alarms.en.png" alt="Alarms"><br><p align="center">Alarms: exceedances, offline, abnormal flags, missing data and more; acknowledge and close</p></td>
  </tr>
</table>

## Architecture

```mermaid
flowchart LR
    D["Data acquisition units<br/>HJ 212 2005 / 2017 / 2025"] -- "TCP (SM4 optional on 2025)" --> A
    subgraph S["env-hub (single process)"]
        A["Access<br/>sessions, versions, encryption, activation, command tracking, backfill"]
        B(["Event bus"])
        P["Platform<br/>ledger, data, completeness, alarms, notifications, permissions, AI"]
        X["Integration<br/>HJ 212 forwarding, push"]
        A --> B --> P
        B --> X
        P -- "commands" --> A
    end
    P --> W["Browser"]
    X --> U["Upper HJ 212 platforms"]
    X --> O["Webhook / MQTT / Kafka"]
    P -.open API / MCP.-> AG["Business systems, external agents"]
```

Frames decoded by the access layer become events on the event bus; storage, alarms, forwarding and push each subscribe on their own, so a slow consumer never holds up device access. In this version all roles run in one process. See [architecture](docs/en/architecture.md).

## Quick start

Requires JDK 21, Maven 3.9+ and Node.js 22.12+.

```bash
# 1. Install the protocol library (not on Maven Central yet; use the tag env-hub is pinned to)
git clone --branch v0.2.0 https://github.com/xiaowu-iot/iot-protocols.git
(cd iot-protocols && mvn -B -pl protocol-hj212 -am install -DskipTests)

# 2. Build the platform (with the web UI)
git clone https://github.com/xiaowu-iot/env-hub.git && cd env-hub
(cd env-hub-web && npm ci && npm run build)
mvn -B verify -Pweb

# 3. Run (for a trial, let unregistered units be registered automatically)
java -jar env-hub-server/target/env-hub.jar --eh.hj212.unknown-device=AUTO_CREATE
```

- Open <http://localhost:8087>. The initial password of `admin` is in `data/initial-admin-password.txt`; the file is deleted once you change the password.
- Point your units at this host, port `9212`. By default unregistered units wait in the "Unregistered" list under Data acquisition units until an administrator registers them; keep that default in production.
- Embedded H2 is used by default with data in `./data`. For production use MySQL 8, see [config/application.yml.example](config/application.yml.example) and [deployment](docs/en/deployment.md).
- API docs: <http://localhost:8087/swagger-ui.html>.

### Try it with the simulator

No units at hand? Start the bundled simulator in another terminal:

```bash
# Three 2017 wastewater units, real-time data every 10 seconds
java -jar env-hub-simulator/target/env-hub-simulator.jar --count=3 --version=2017 --rtd-interval=10

# A 2025 flue gas unit with SM4 encryption and network activation (assign its MN under Ledger → Data acquisition units → Pending activation)
java -jar env-hub-simulator/target/env-hub-simulator.jar --version=2025 --medium=gas --encrypt --key=1234567890abcdef --activate
```

The simulator can also produce exceedances, faults and offline periods with backfill, and answers commands from the platform. See [simulator](docs/en/simulator.md).

### Docker

```bash
docker compose -f docker/compose.yaml up -d      # single node + MySQL 8 (build the jar first, step 2 above)
```

## Features

- **Device access**: mixed HJ 212 versions; sticky / partial packets, length in UTF-8 bytes, CRC; split packets grouped by MN + CN + PNUM + DataTime; several connections per MN; unregistered units auto-registered, held for review or rejected; 2025 SM4 encryption, key management, network activation, heartbeats, refill; when a field unit asks for time sync (1013), the platform sends its current time (1012)
- **Ledger**: organizations, sites (wastewater, flue gas, ambient air, surface water, noise, dust…), DAUs, monitoring instruments (3019 unique device IDs), the Annex B factor dictionary plus custom factors, per-site factor units, decimals and limits
- **Data**: real-time, minute, hourly, daily, running state, running time, raw data, noise, standard checks, furnace temperature and field device info (3020) all stored with every field kept; DataTime as the standard defines it; data flags interpreted per version; live board, site map, trends, multi-site queries and export
- **Completeness and emissions**: Annex G hourly validity, negative / zero value correction, 75% daily validity, transmission and valid rates; Annex D hourly / daily emissions; a site × hour calendar with one-click backfill of missing hours, optional automatic backfill
- **Commands**: every downlink command of table 12 as a form, tracked from 9011 through data to 9012, QnRtn / ExeRtn explained, resent on timeout; MN assignment, key change and password change run through dedicated flows that keep the ledger in sync
- **Frame tools**: frame monitor, temporary capture, segment-by-segment parsing, frame building, length and CRC calculation, SM4 encrypt / decrypt
- **Alarms**: exceedance (upper / lower limits, N in a row), offline, abnormal flags, constant value, sudden jump, missing data, key expiring, forwarding down; data from shutdown, maintenance or refill does not trigger exceedances; DingTalk, WeCom, Feishu, email and webhook notifications; handling ends at acknowledge and close
- **Integration**: HJ 212 forwarding (pass-through / rebuild, cross-version, re-encryption, resend after outages, history requests from upper platforms), data push (Webhook / MQTT / Kafka), open API
- **AI and agents**: frame explanation, access diagnosis, data anomaly analysis, platform assistant, ops patrol, MCP Server; bring your own model (OpenAI-compatible API or Claude), off by default
- **System**: users, roles, permissions, organizations and data scopes, login logs, audit logs, notification channels, settings, platform monitor (connections, frame rates, backlogs, link states), dark theme

The platform contains no regulatory workflows (dispatching, review, assessment reports and the like). Business systems connect through HJ 212 forwarding, data push, the open API or MCP.

## Ports

| Port | Purpose |
|---|---|
| 8087 | Web: console, API, WebSocket, open API, MCP |
| 9212 | HJ 212 unit access |

## Configuration

Put the deployment configuration in `config/application.yml` next to the jar, copied from [config/application.yml.example](config/application.yml.example). The usual ones:

| Setting | Default | Meaning |
|---|---|---|
| `eh.hj212.port` | 9212 | Unit access port |
| `eh.hj212.unknown-device` | PENDING | Unregistered units: AUTO_CREATE / PENDING / REJECT |
| `eh.hj212.key.*` | 90 days valid, reminder 7 days ahead | 2025 key lifetime and rotation grace period |
| `eh.data.*-retention-days` | real-time 90 days, minute 400 days | Monitoring data retention; hourly and daily data are kept |
| `eh.platform.retention.*` | see section 8 of the deployment guide | Retention of logs, command records, alarms, AI conversations and other records |
| `eh.validity.*` | — | Missing-data cutoff, valid minutes for flue gas, oxygen-enriched sites, wastewater correction rules |
| `eh.backfill.auto.enabled` | false | Automatic backfill |
| `eh.integration.outbound.*` | loopback and link-local blocked | Outbound address check for push and forwarding |
| `eh.integration.push.kafka-allowed-servers` | empty (no Kafka targets) | Kafka clusters that push targets may use |
| `eh.ai.enabled` | false | Master switch for AI and MCP |
| `spring.datasource.*` | H2 | Switch to MySQL 8 |

## Docs

| Document | Description |
|---|---|
| [Architecture](docs/en/architecture.md) | Modules, events, frame processing, data storage |
| [Deployment](docs/en/deployment.md) | Single node, MySQL, Docker, reverse proxy, key files, secure defaults, retention and limits |
| [HJ 212 forwarding](docs/en/hj212-forward.md) | Pass-through and rebuild, cross-version flag mapping, resend and RF=1, history requests |
| [Data push](docs/en/push.md) | Subscriptions, message format, templates, webhook signatures, reliable delivery |
| [Open API](docs/en/open-api.md) | Tokens, endpoints, error codes |
| [MCP](docs/en/mcp.md) | Connecting, access keys, tools, confirming writes |
| [AI and agents](docs/en/ai.md) | Models, rules first, what is sent to the model, confirming writes |
| [Data validity and emissions](docs/en/validity-emission.md) | How Annex G, 8.1.1 and Annex D are implemented |
| [Simulator](docs/en/simulator.md) | Options, scenarios, commands it answers |
| [Development](docs/en/development.md) | Environment, build, coding, i18n, database and testing conventions |
| [Web UI](env-hub-web/README.en.md) | Frontend project and i18n conventions |

## Development

```bash
mvn -B verify                                   # build and run the backend tests
cd env-hub-web
npm run dev                                     # frontend dev server (proxies to 8087)
npm run type-check && npm run lint && npm run i18n:check
```

## Project layout

```
env-hub-core/          Shared kernel: events, event bus, module interfaces, i18n, encryption, file storage
env-hub-access/        HJ 212 access: sessions, versions, encryption and keys, activation, command tracking, backfill
env-hub-platform/      Platform: ledger, data, completeness and emissions, alarms, notifications, command center, frame tools, permissions, audit, platform monitor
env-hub-integration/   Integration: HJ 212 forwarding, data push, open API
env-hub-ai/            AI and agents: model gateway, AI assist, platform assistant, ops patrol, MCP Server
env-hub-server/        Entry point: one jar wiring all modules
env-hub-simulator/     Command-line DAU simulator
env-hub-web/           Web UI: Vite + Vue 3 + TypeScript + Element Plus
docker/                Dockerfile and compose
config/                Configuration example
docs/                  Documentation
```

Stack: JDK 21 (virtual threads, records, sealed types + pattern matching), Spring Boot 4.2, Netty, H2 / MySQL 8 + Flyway, Vue 3. Protocol codecs live in [iot-protocols](https://github.com/xiaowu-iot/iot-protocols).

## Roadmap

- Split-role and multi-node deployment: a cross-process event bus and command gateway, so access, platform and integration can scale separately
- Receiving Annex H multimedia files and VOCs spectra over HTTP

## Support

If env-hub helps you, please give it a ⭐ Star or share it with others working on environmental monitoring platforms. That means a lot.

Questions and ideas are always welcome in Issues.

If you'd like to, you can also buy the author a coffee. Every bit goes into keeping the project maintained. Thank you!

<p>
  <img src="docs/images/sponsor-card-wechat-en.png" alt="WeChat Pay" width="240">
  &emsp;&emsp;&emsp;&emsp;&emsp;
  <img src="docs/images/sponsor-card-alipay-en.png" alt="Alipay" width="240">
</p>

Please make sure the payee shows as "小物学长". Only the QR codes in this official repository are valid.

Names are shown as they appear in the payment record (masked). If you'd like a different name or a link to your GitHub profile, open an issue or message me on QQ (177183719).

### Thanks

| Name | Date |
|---|---|
| 🦊\*u | 2026-12 |

[See the full list](https://github.com/xiaowu-iot/.github/blob/main/SPONSORS.md)

## License

[Apache-2.0](LICENSE), see [NOTICE](NOTICE).

## Contact

Author: 小物学长

- **QQ**: 177183719
- **Email**: 177183719@qq.com
- Questions and feature requests are welcome as [issues](https://github.com/xiaowu-iot/env-hub/issues)
