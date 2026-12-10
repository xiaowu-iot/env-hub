[简体中文](README.md) | English

# env-hub

An open-source HJ 212 environmental monitoring device platform: mixed access for the 2005 / 2017 / 2025 versions, including SM4 encryption and network activation from the 2025 version, ready out of the box. Data can be forwarded to upper HJ 212 platforms, pushed to Webhook / MQTT / Kafka, or served to any system through the open API. AI assistance and agents are built in (off by default).

The platform covers **connecting devices, seeing the data, sending commands and sharing the data**. It does not include regulatory workflows.

> **Status: under development.** What is done so far is the project skeleton: multi-module layout, sign-in and permissions, organizations, users and roles, audit logs, system settings, notification channels, platform monitoring, open API tokens, the push center skeleton and the admin console shell (Chinese and English). HJ 212 access, ledgers, monitoring data, commands, alarms, forwarding and push, and AI are being built step by step; unfinished pages show a placeholder in the console.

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

The HJ 212 protocol comes from protocol-hj212 in [iot-protocols](https://github.com/xiaowu-iot/iot-protocols), pinned to a released version (see `iot-protocols.version` in the root pom). Once the access module uses the library, if that version is not yet on Maven Central, install the library locally from the matching tag first.

## Run

```bash
java -jar env-hub-server/target/env-hub.jar
```

- Admin console: <http://localhost:8087>
- The initial password of `admin` is in `data/initial-admin-password.txt` under the data directory. Change it after signing in; the file is then deleted automatically.
- Data acquisition units connect on port 9212; Appendix H file uploads use port 9213.
- An H2 database in the data directory is used by default; MySQL 8 is also supported. For deployment, copy `config/application.yml.example` to `config/application.yml` next to the jar and change only what you need.
- API docs: <http://localhost:8087/swagger-ui.html>

## License

[Apache License 2.0](LICENSE)
