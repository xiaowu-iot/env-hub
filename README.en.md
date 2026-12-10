[简体中文](README.md) | English

# env-hub

An open-source HJ 212 environmental monitoring device platform: mixed access for the 2005 / 2017 / 2025 versions, including SM4 encryption and network activation from the 2025 version, ready out of the box. Data can be forwarded to upper HJ 212 platforms, pushed to Webhook / MQTT / Kafka, or served to any system through the open API. AI assistance and agents are built in (off by default).

The platform covers **connecting devices, seeing the data, sending commands and sharing the data**. It does not include regulatory workflows.

> **Status: under development.** Done so far: HJ 212 access (mixed 2005 / 2017 / 2025, SM4 encryption, network activation, command sending and tracking, several connections per MN), the command-line simulator, sign-in and permissions, organizations, users and roles, audit logs, system settings, notification channels, platform monitoring, open API tokens, the push center skeleton and the admin console shell (Chinese and English). Ledgers, data storage and queries, alarms, forwarding and push, and AI are being built step by step; device registration currently lives in memory (configuration or API), and unfinished pages show a placeholder in the console.

## Modules

| Module | Contents |
|---|---|
| env-hub-core | Events and bus, interfaces between modules, common responses, i18n, file storage |
| env-hub-access | HJ 212 access: sessions, version detection, encryption and keys, activation, command tracking, backfill |
| env-hub-platform | Ledgers, monitoring data, alarms and notifications, organizations and permissions, settings, platform monitoring |
| env-hub-integration | HJ 212 forwarding, data push, open API |
| env-hub-ai | Model gateway, AI assistance, assistant, ops patrol, MCP |
| env-hub-server | Entry point; one jar enables roles (access / platform / integration) |
| env-hub-web | Admin console (Vite + Vue 3 + TypeScript + Element Plus) |
| env-hub-simulator | Command-line data acquisition unit simulator for development and integration testing |

## Build

Requires JDK 21, Maven 3.9+ and Node.js 22.12+.

```bash
# Frontend
cd env-hub-web
npm install
npm run build
cd ..

# Backend (-Pweb packs the frontend into the jar)
mvn -B clean verify -Pweb
```

The result is `env-hub-server/target/env-hub.jar`. Leave out `-Pweb` to build without the frontend.

The HJ 212 protocol comes from protocol-hj212 in [iot-protocols](https://github.com/xiaowu-iot/iot-protocols), pinned to a released version (see `iot-protocols.version` in the root pom, currently 0.2.0). If that version is not yet on Maven Central, install the library locally from tag `v0.2.0` first.

## Run

```bash
java -jar env-hub-server/target/env-hub.jar
```

- Admin console: <http://localhost:8087>
- The initial password of `admin` is in `data/initial-admin-password.txt` under the data directory. Change it after signing in; the file is then deleted automatically.
- Data acquisition units connect on port 9212; Appendix H file uploads use port 9213.
- An H2 database in the data directory is used by default; MySQL 8 is also supported. For deployment, copy `config/application.yml.example` to `config/application.yml` next to the jar and change only what you need.
- API docs: <http://localhost:8087/swagger-ui.html>

## Quick start

The repository ships a command-line data acquisition unit simulator, env-hub-simulator. After the build it is at `env-hub-simulator/target/env-hub-simulator.jar`; no other tool is needed.

1. Start the platform and let it create records for unregistered devices automatically (keep the default review mode in production):

   ```bash
   java -jar env-hub-server/target/env-hub.jar --eh.hj212.unknown-device=AUTO_CREATE
   ```

2. In another terminal start the simulator: three HJ 212-2017 wastewater units, real-time data every 10 seconds and minute data every minute:

   ```bash
   java -jar env-hub-simulator/target/env-hub-simulator.jar --port=9212 --count=3 --version=2017 --rtd-interval=10
   ```

   Every 30 seconds the simulator prints how many units are online, how many frames were sent and how many 9014 / 9013 replies came back. See `--help` for the rest: `--version=2005|2017|2025`, `--medium=water|gas`, encryption `--encrypt --key=...`, activation `--activate`, and scenarios `--scenario=NORMAL|OVER_LIMIT|FAULT|OFFLINE` (the offline scenario resends cached data after reconnecting, with RF=1 on 2025).

3. HJ 212-2025 encryption and network activation: the simulator uploads 1001 with an empty MN and lands in the pending-activation list; once an administrator assigns an MN the platform sends 1002 and the unit comes online under the new MN, uploading encrypted data:

   ```bash
   java -jar env-hub-simulator/target/env-hub-simulator.jar --version=2025 --medium=gas --encrypt --key=1234567890abcdef --activate --rtd-interval=10

   # Sign in for a token (the password is in data/initial-admin-password.txt)
   TOKEN=$(curl -s -H 'Content-Type: application/json' -d '{"username":"admin","password":"INITIAL_PASSWORD"}' \
     http://localhost:8087/api/v1/auth/login | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')
   # Create a site first and note the returned site ID
   curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"orgId":1,"name":"Stack 2","siteType":"WASTEGAS"}' http://localhost:8087/api/v1/sites
   # Pending activations; note the record id
   curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8087/api/v1/activations
   # Assign the MN and register the initial key; returns a command ID, see GET /api/v1/commands/{commandId}
   curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"siteId":"SITE_ID","mn":"010000A8900016F000169DC0","initialKey":"1234567890abcdef"}' \
     http://localhost:8087/api/v1/activations/RECORD_ID/approve
   ```

4. List connections and send a command (1011, read the unit's clock):

   ```bash
   curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8087/api/v1/access/sessions
   curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"mn":"888888800000000000000001","cn":"1011"}' http://localhost:8087/api/v1/access/commands
   ```

## License

[Apache License 2.0](LICENSE)
