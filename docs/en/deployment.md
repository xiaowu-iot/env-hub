[简体中文](../deployment.md) | English

# Deployment

## 1. Deployment model

This version officially supports a **single node**: access, platform, integration and AI run in one process with an in-process event bus. That is the default; leave `eh.roles` empty.

- Split-role deployment (access, platform and integration in separate processes) and multi-node deployment are planned, waiting for cross-process implementations of the event bus and command gateway; see section 11.
- The platform has a database-backed lease (`eh.platform.lease`): alarm evaluation, completeness recalculation, automatic backfill, data cleanup and scheduled patrols run only on the node holding the lease. It is only a safeguard so that scheduled jobs do not run twice if several platform nodes are started by mistake; **it does not mean multiple nodes are supported**.
- Docker Compose likewise ships a single node + MySQL.

## 2. Running

```bash
java -jar env-hub.jar
```

- The data directory defaults to `data/` under the working directory (`eh.data-dir`): the H2 database, key files and exports. Logs go to `logs/`.
- Put the deployment configuration in `config/application.yml` under the working directory, copied from [config/application.yml.example](../../config/application.yml.example); change only what you need.
- The initial password of `admin` is written to `data/initial-admin-password.txt`, which is deleted after the first password change. You can also set it before the first start with `eh.platform.security.bootstrap-admin-password`.
- Ports: Web 8087 (browser, API, WebSocket, open API, MCP) and unit access 9212. Open both in the firewall.
- Health check: `GET /actuator/health`.

Register `java -jar env-hub.jar` as a service with systemd, WinSW or similar, with the jar's directory as the working directory (`data/`, `config/` and `logs/` are relative to it). Size the JVM for the machine, for example `-Xmx2g`.

## 3. Database

### MySQL 8 (recommended for production)

```sql
CREATE DATABASE env_hub DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'env_hub'@'%' IDENTIFIED BY 'change-me';
GRANT ALL ON env_hub.* TO 'env_hub'@'%';
```

```yaml
spring:
  datasource:
    url: jdbc:mysql://127.0.0.1:3306/env_hub?useUnicode=true&characterEncoding=utf8&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&rewriteBatchedStatements=true
    username: env_hub
    password: change-me
```

- Flyway creates and upgrades the schema on startup; there are no scripts to run by hand.
- **All timestamps are stored in UTC.** Keep `connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true` in the URL. Display and daily statistics use `eh.zone` (Asia/Shanghai by default).
- Real-time and minute data use monthly tables (`eh_rtd_yyyyMM` and so on); whole expired months are dropped.
- Switching from H2 to MySQL does not migrate data, so decide up front.

### H2 (trial)

By default an H2 file database in the data directory is used, so the jar runs right after download. That suits trials and small setups. Note that the default URL contains `AUTO_SERVER=TRUE`, which makes H2 open an extra TCP port so other processes can share the database. Use MySQL in production; if you stay on H2, remove `AUTO_SERVER=TRUE`:

```yaml
spring:
  datasource:
    url: jdbc:h2:file:./data/db/env-hub;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE
```

## 4. Docker

```bash
# Build the jar first (with the web UI)
(cd env-hub-web && npm ci && npm run build)
mvn -B verify -Pweb

# Single node + MySQL 8
docker compose -f docker/compose.yaml up -d
```

- The image contains only the built jar (JRE 21, runs as a non-root user), with volumes `/app/data` and `/app/logs` and ports 8087 and 9212.
- Change database passwords with `EH_DB_PASSWORD` and `EH_DB_ROOT_PASSWORD`, or an `.env` file next to the compose file.
- Put the deployment configuration in `docker/config/application.yml` (see `application.yml.example` there); it is mounted at `/app/config`.
- Initial password: `docker compose -f docker/compose.yaml exec env-hub cat /app/data/initial-admin-password.txt`.
- The container time zone does not affect data: the database stores UTC and the business time zone is `eh.zone`.

## 5. Reverse proxy

Put the web port behind a reverse proxy such as Nginx and let it terminate HTTPS.

- **Forwarded headers**: behind a proxy you must set

  ```yaml
  server:
    forward-headers-strategy: framework   # or native
  ```

  and have the proxy send `X-Forwarded-For` and `X-Forwarded-Proto`. Otherwise the platform sees the proxy's address for every client: the per-IP login throttling treats everyone as one IP, and login and audit logs record the wrong IP. The IP allowlist of open API tokens is affected the same way.
- **WebSocket**: `/ws` needs protocol upgrade on the proxy (in Nginx, `proxy_http_version 1.1` plus the `Upgrade` and `Connection` headers). The AI assistant streams over SSE, so turn off response buffering for `/api/v1/ai/chat` (`proxy_buffering off`).
- **CSP**: add a Content-Security-Policy header at the proxy as another layer against XSS. The login token is kept in browser local storage, and CSP stops injected scripts from reading it. A starting point:

  ```
  default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline';
  img-src 'self' data: blob: https://webrd01.is.autonavi.com https://webrd02.is.autonavi.com https://webrd03.is.autonavi.com https://webrd04.is.autonavi.com;
  connect-src 'self'; frame-ancestors 'self'; object-src 'none'; base-uri 'self'
  ```

  Adjust `img-src` to the map tile service you use (AMap, Tianditu, OpenStreetMap). The page has a small inline script that applies the dark theme before first paint; if `script-src 'self'` blocks it, dark mode merely flashes white on load.

## 6. Key files

Secret fields are stored encrypted; the UI and API show only fingerprints or `******`. The key files live in `data/keys/`, are generated on first start and readable only by the current user:

| File | Encrypts | Setting |
|---|---|---|
| `master.key` (master key) | Unit keys and access passwords, upper platform passwords and keys, tokens and secrets of push targets and notification channels, model API keys | `eh.hj212.key.master-key-file` can point elsewhere |
| `jwt.key` | Login token signatures | `eh.platform.security.jwt-secret` can provide the value |

- **Back up `data/keys/` separately from the database.** The database alone does not reveal these secrets; conversely, without the key files the encrypted fields cannot be read and must be entered again.
- Notification channel addresses, signing secrets and header values (DingTalk, WeCom, Feishu, webhook) are encrypted with the master key as well and masked in API responses. Values stored as plain text by earlier versions are encrypted row by row by a background job after startup.
- Earlier versions encrypted push targets with a separate `integration.key`, which is no longer generated. When upgrading old data, put that file in the directory of the master key file or in `{eh.data-dir}/keys/`; after startup the old ciphertext is re-encrypted with the master key in the background, and the file is no longer needed.
- The startup log prints the master key fingerprint (first 8 hex digits of SHA-256), which the platform monitor page shows as well.

## 7. Security-related defaults

| Item | Default | Notes |
|---|---|---|
| Unregistered units | `PENDING`, held in the unregistered list | `AUTO_CREATE` is handy for trials, not recommended in production |
| Outbound addresses for push and forwarding | Loopback and link-local (including cloud metadata addresses) blocked, private networks allowed | On a public cloud consider `eh.integration.outbound.allow-private: false` plus precise `allow-cidrs` |
| Notification webhook addresses | Local and private addresses blocked | Allow internal receivers with `eh.platform.notify.outbound.allowed-hosts` |
| Model API addresses | Local and private addresses blocked | Allow local or internal models (such as Ollama) with `eh.ai.outbound.allowed-hosts` |
| AI and MCP | Off | Available after `eh.ai.enabled: true` |
| Kafka push targets | Not allowed | Can be created once trusted clusters are listed in `eh.integration.push.kafka-allowed-servers` (section 8) |
| Platform-wide configuration | Super administrator only | System settings, roles, push targets and subscriptions, forwarding upper platforms and bindings, AI models, MCP keys for all organizations, and global alarm rules (forwarding-down rules and "all DAUs" rules of a top-level organization). Users limited to an organization scope, including child-organization administrators holding the built-in Administrator role, can only view them (push and forwarding show only what relates to their own sites); changes return 403 |
| CORS | Only `http://localhost:5173` for development | Set `eh.platform.web.cors-allowed-origins` when the UI is served elsewhere |
| Failed logins | Account locked for 15 minutes after 5 failures; 50 failures per IP | `eh.platform.security.*`; behind a proxy, configure forwarded headers first (section 5) |

## 8. Retention and limits

### Retention

Data that keeps growing has a retention period. Real-time and minute data are dropped a whole monthly table at a time, and the forwarding queue is trimmed by the forwarding module itself; everything else is deleted in batches by the platform's cleanup job early every morning (`eh.platform.retention.batch-size` rows per batch, 5,000 by default). The job runs only on the node holding the lease, and cleans the AI tables even when AI is turned off. A value of 0 means keep forever. In the table, `retention.*` is short for `eh.platform.retention.*`.

| Data | Default | Setting |
|---|---|---|
| Real-time data | 90 days (monthly tables dropped) | `eh.data.rtd-retention-days` |
| Minute data | 400 days (monthly tables dropped) | `eh.data.minute-retention-days` |
| Other data, field device info | 400 days | `eh.data.other-retention-days` |
| Hourly and daily data | Kept | — |
| Completeness results, hourly / daily emissions | Kept (like hourly and daily data) | `retention.validity-hour-days`, `retention.emission-days` |
| Change history of statistics | 400 days | `retention.stat-revision-days` |
| Frames from temporary captures | 24 hours after the capture ends | `eh.hj212.raw-capture-retention` |
| Online / offline records (closed ones only) | 180 days | `retention.online-log-days` |
| Command records and their events (by send time) | 180 days | `retention.command-days` |
| Finished backfill tasks | 180 days | `retention.backfill-task-days` |
| Unregistered / pending-activation units | Removed after 30 days without being seen (connected ones keep refreshing) | `retention.pending-device-days` |
| Closed alarms (by close time) | 365 days | `retention.closed-alarm-days` |
| Audit and login logs | 180 days | `retention.audit-log-days`, `retention.login-log-days` |
| Notification records | 90 days | `eh.platform.notify.record-retention-days` |
| Forwarding queue: sent / dead letters | 3 days / 30 days | `eh.integration.forward.sent-retention` / `dead-retention` |
| Push dead letters | 30 days | `retention.push-dead-days` |
| Push per-minute statistics | 7 days | `eh.integration.push.stats-retention-days` |
| AI conversations (with messages, by last activity) | 180 days | `retention.ai-conversation-days` |
| Handled or expired AI pending actions | 90 days | `retention.ai-action-days` |
| AI call and tool logs | 30 days | `eh.ai.log-retention-days` |
| Access diagnosis records | 180 days | `eh.ai.assist.diagnosis-retention-days` |
| Patrol reports | 90 days | `eh.ai.patrol.retention-days` |

### Queries, exports and data time

Requests beyond these limits get a 400 response, and the UI shows the reason.

| Item | Default | Setting |
|---|---|---|
| Time span of one query on the real-time table, statistics tables, exports and other data | Real-time 31 days, minute 93 days, hourly 1,830 days, daily 3,660 days, other data 366 days | `eh.data.query-max-span.rtd` / `minute` / `hour` / `day` / `other` |
| Time span of one curve or emissions query | Real-time 7 days, minute 31 days, hourly 366 days, daily 1,830 days | Fixed |
| One export | Up to 500 sites and 100,000 rows | `eh.data.export-max-sites`; the row limit is fixed |
| Query time range | Between 2000-01-01 and 2100-01-01 | Fixed |
| Data time accepted for storage | No earlier than 1,830 days ago and no later than 31 days ahead; anything outside is not stored and creates no tables | `eh.data.max-past-days` / `max-future-days` (0 for no limit) |
| Latest values (overview, map) | Data timed more than 10 minutes in the future is not used as the latest value | `eh.data.latest-future-tolerance` |

### Backfill

| Item | Default | Setting |
|---|---|---|
| Tasks created per request | 500 (manual requests above this get a 400; automatic backfill takes the most recent ones) | `eh.backfill.max-tasks-per-request` |
| Hours / time ranges selected per request | 2,000 / 100 | `eh.backfill.max-hours` / `max-ranges` |
| Longest single time range | Minute 31 days, hourly 366 days, daily 3,660 days | `eh.backfill.max-span.minute` / `hour` / `day` |
| Queue time before a task expires | 7 days (when the unit stays offline or disabled); expired tasks can be retried in the UI | `eh.backfill.queue-timeout` |

### Push and forwarding

| Item | Default | Setting |
|---|---|---|
| Kafka clusters a target may use | Kafka targets are not allowed until you list trusted clusters (`host:port`, written as in the target) | `eh.integration.push.kafka-allowed-servers` |
| Replay by time range (push) | Up to 31 days and 50,000 messages | `eh.integration.push.replay-max-days` / `replay-max-messages` |
| Resend by time range (forwarding) | Up to 50,000 frames; range: real-time, minute and other data 31 days, hourly 366 days, daily 1,830 days | `eh.integration.forward.replay-max-rows`; ranges are fixed |
| History requests from upper platforms | Up to 5,000 records per request; same range limits, beyond which 9012 ExeRtn=3 is returned | `eh.integration.forward.extract-max-rows` |
| Concurrent upper-platform requests | One history request at a time per link; up to 8 requests at a time per upper platform (history, time and so on), extra ones get 9011 QnRtn=2 | `eh.integration.forward.max-upstream-requests` |

## 9. Outbound access

| Destination | Port | When |
|---|---|---|
| Upper HJ 212 platforms | As given by the upper platform | HJ 212 forwarding configured |
| Webhook / MQTT / Kafka | The target's port | Data push configured |
| DingTalk, WeCom, Feishu, SMTP | 443 / 465 etc. | Notification channels configured |
| Model APIs | 443 | AI enabled |
| Map tile services | 443 | Accessed by the browser, not the server |

## 10. Backup and upgrade

- Backup: the database (with H2, copy `data/db/` while stopped; with MySQL use mysqldump) + `data/keys/` (stored separately) + `config/application.yml`.
- Upgrade: stop → back up → replace the jar → start; Flyway upgrades the schema. Before 1.0, APIs and settings may change, so read the release notes first.

## 11. Roadmap

- **Split-role and multi-node deployment**: cross-process event bus and command gateway (the interfaces are already in core), so access, platform and integration nodes can scale separately.
- **Annex H multimedia files and VOCs spectra**: receiving files uploaded by field devices over HTTP and linking them to 2013 raw data.
