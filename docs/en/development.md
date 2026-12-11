[简体中文](../development.md) | English

# Development

## 1. Environment

| Item | Requirement |
|---|---|
| JDK | 21 (Temurin). The protocol library [iot-protocols](https://github.com/xiaowu-iot/iot-protocols) targets 8; the platform uses Java 21 features |
| Maven | 3.9+ |
| Node.js | 22.12+, only for the web UI (`env-hub-web`) |
| Framework | Spring Boot 4.2 (Spring Framework 7, Hibernate 7, Jackson 3, Spring Security 7) |

The protocol library is pinned to a released version (`iot-protocols.version` in the root pom). Until it is on Maven Central, install it from the matching tag:

```bash
git clone --branch v0.2.0 https://github.com/xiaowu-iot/iot-protocols.git
(cd iot-protocols && mvn -B -pl protocol-hj212 -am install -DskipTests)
```

```bash
mvn -B verify                          # build and run the backend tests
mvn -B verify -Pweb                    # pack the web UI into the jar (run npm run build in env-hub-web first)
java -jar env-hub-server/target/env-hub.jar
```

## 2. Modules

| Module | Package | Content | Depends on |
|---|---|---|---|
| `env-hub-core` | `core` | Events, bus, module interfaces, common responses, i18n, encryption, file storage | — |
| `env-hub-access` | `access` | HJ 212 access: sessions, versions, encryption and keys, activation, command tracking, backfill requests, raw frames | core, protocol-hj212 |
| `env-hub-platform` | `platform` | Ledger, data storage and queries, completeness and emissions, alarms, notifications, command center, frame tools, organizations and permissions, audit, settings, platform monitor, leases | core, protocol-hj212 |
| `env-hub-integration` | `integration` | HJ 212 forwarding, data push, open API | core, platform, protocol-hj212 |
| `env-hub-ai` | `ai` | Model gateway, AI assist, platform assistant, ops patrol, MCP Server | core, platform, protocol-hj212 |
| `env-hub-server` | — | Entry point, default configuration, end-to-end tests | all |
| `env-hub-simulator` | `simulator` | Command-line DAU simulator | protocol-hj212 |
| `env-hub-web` | — | Web UI (Vue 3 + Vite + TypeScript), a separate npm project | — |

Packages start with `io.github.xiaowuiot.env.<module>`. Access and platform interact only through the interfaces and events in core (`EventBus`, `DeviceDirectory`, `SessionRegistry`, `CommandGateway`, `KeyVault`), never by referencing each other's classes.

## 3. Code style

- **Java 21**: records for value objects, DTOs and events; `sealed` hierarchies with `switch` pattern matching; virtual threads for background work, and `ReentrantLock` rather than `synchronized` around IO in virtual threads. No database access on Netty IO threads (a test guard enforces it).
- **Lombok**: `@Data` for configuration classes and forms; `@Getter @Setter` (not `@Data`) for JPA entities; constructor injection with `@RequiredArgsConstructor` + `private final`; `@Slf4j` logging with key fields such as the MN.
- **Layers**: `controller` (validation and conversion only) → `service` (business logic, transactions) → `repository`, packaged by feature.
- **Comments** are written in Chinese; for HJ 212 logic, cite the clause (such as "6.4.4" or "Annex G.3 b").

## 4. i18n

- Every message shown to users (exceptions, validation messages, export headers, notifications) goes through i18n: `Messages` / `BizException.i18n` on the backend, with bundles in each module's `src/main/resources/i18n/<module>.properties` (English, the fallback) and `<module>_zh.properties` (Chinese), UTF-8.
- Messages with arguments follow MessageFormat: `{0}`, `{1}`, and single quotes doubled as `''`. Messages without arguments are output as-is, with single quotes written once.
- `I18nBundlesTest` in `env-hub-server` checks that Chinese and English keys match, no value is empty, arguments match between languages, single quotes are written correctly, every error code has both texts, and every key hard-coded in the source exists.
- Web UI texts live in `env-hub-web/src/locales/<language>/<module>.ts`; run `npm run i18n:check` before committing.

## 5. API

- Console API `/api/v1/<resource>` (plural nouns), open API `/open/v1/...`, WebSocket `/ws/...`, MCP `/mcp`.
- Responses use `ApiResponse<T>`, pages `PageResult<T>` (pages start at 1); 64-bit IDs are always strings in JSON.
- Throw `BizException(errorCode)` on errors; the global handler turns it into an `ApiResponse`. Error code ranges: 4xx / 5xx general, 10xxx access and commands, 20xxx platform, 40xxx integration, 50xxx AI.
- Validate with `jakarta.validation` + `@Valid`; authorize with `@PreAuthorize("hasAuthority('module:action')")`; audit writes with `@Audited`.
- Annotate endpoints for OpenAPI; docs are at `/swagger-ui.html`.

## 6. Database

- Flyway manages the schema with scripts in each module's `src/main/resources/db/migration/`, versioned by module: platform V100–V199, integration V200–V299, ai V300–V399. They share one history table with `spring.flyway.out-of-order: true`. Released scripts are never edited; schema changes always come as new scripts.
- SQL must work on both H2 (MySQL mode) and MySQL 8: only `BIGINT`, `INT`, `SMALLINT`, `VARCHAR`, `TEXT`, `BOOLEAN`, `DOUBLE`, `DECIMAL` and `TIMESTAMP(3)`; no stored procedures, triggers, `ENUM` or `JSON` types (JSON goes into `TEXT`).
- Table prefix `eh_`, snowflake `BIGINT` primary keys, times as `Instant`, stored in UTC.
- Large tables such as monitoring data use `JdbcTemplate` batch writes and monthly tables, not JPA.
- `MySqlCompatibilityTest` runs all migrations on MySQL 8 through Testcontainers; it is skipped locally without Docker and runs in CI.

## 7. Permissions

| Area | Permissions |
|---|---|
| System | `org:view` `org:manage` `user:view` `user:manage` `role:manage` `setting:manage` `audit:view` `ops:view` `dashboard:view` |
| Ledger | `site:view` `site:manage` `dau:view` `dau:manage` `dau:activate` `dau:key` `instrument:view` `instrument:manage` `factor:view` `factor:manage` |
| Data | `monitor:view` `data:view` `data:export` `validity:view` `backfill:manage` |
| Commands and tools | `command:view` `command:send` `raw:view` `raw:capture` `tool:use` |
| Alarms and notifications | `alarm:view` `alarm:handle` `notify:view` `notify:manage` |
| Integration | `forward:view` `forward:manage` `push:view` `push:manage` `openapi:view` `openapi:manage` |
| AI | `ai:use` `ai:manage` `mcp:manage` `patrol:view` `patrol:manage` |

The built-in role "Administrator" has every permission; "Monitor" is read-only (overview, monitoring data, alarms, ledger).

Besides permissions there is a data scope: everyone except the super administrator sees only their own organization and its children. Platform-wide configuration (system settings, roles, push targets and subscriptions, forwarding upper platforms and bindings, AI models, MCP keys for all organizations, global alarm rules) can be changed only by the super administrator. Users limited to an organization scope, including child-organization administrators holding the built-in Administrator role, can only view it even with the matching permission: the backend returns 403 and the UI hides or disables write actions (`auth.canGlobal`).

## 8. Configuration

- One `@ConfigurationProperties` class per module (prefix `eh.<module>`), **with defaults in the class**; `application.yml` only overrides them. The deployment example is `config/application.yml.example`.
- Optional features (AI, MQTT, Kafka, automatic backfill) are off by default and do not affect startup when unconfigured.

## 9. Testing

- JUnit 5 + AssertJ. Protocol tests use real frames built by the protocol library, with the Annex C examples of the standard as regression cases.
- Business rules (completeness, emissions, alarms, cross-version forwarding, push retries) must have unit tests.
- End-to-end tests live in `env-hub-server` and drive real connections with the bundled simulator.
- Tests that need a database use H2 and no external services.

## 10. Commits

- Commit messages are written in Chinese and say what changed.
- Never commit `config/application.yml`, `data/`, `logs/` or key files.
