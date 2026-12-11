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
| `master.key` (master key) | Unit keys and access passwords, model API keys | `eh.hj212.key.master-key-file` can point elsewhere |
| `integration.key` | Upper platform passwords and keys, push target passwords and signing secrets | Fixed at `{eh.data-dir}/keys/` |
| `jwt.key` | Login token signatures | `eh.platform.security.jwt-secret` can provide the value |

- **Back up `data/keys/` separately from the database.** The database alone does not reveal these secrets; conversely, without the key files the encrypted fields cannot be read and must be entered again.
- Notification channel addresses and signing secrets (DingTalk, WeCom, Feishu, webhook) are currently stored as-is and masked in API responses; treat the database itself as sensitive.
- The startup log prints the master key fingerprint (first 8 hex digits of SHA-256), which the platform monitor page shows as well.

## 7. Security-related defaults

| Item | Default | Notes |
|---|---|---|
| Unregistered units | `PENDING`, held in the unregistered list | `AUTO_CREATE` is handy for trials, not recommended in production |
| Outbound addresses for push and forwarding | Loopback and link-local (including cloud metadata addresses) blocked, private networks allowed | On a public cloud consider `eh.integration.outbound.allow-private: false` plus precise `allow-cidrs` |
| Notification webhook addresses | Local and private addresses blocked | Allow internal receivers with `eh.platform.notify.outbound.allowed-hosts` |
| Model API addresses | Local and private addresses blocked | Allow local or internal models (such as Ollama) with `eh.ai.outbound.allowed-hosts` |
| AI and MCP | Off | Available after `eh.ai.enabled: true` |
| CORS | Only `http://localhost:5173` for development | Set `eh.platform.web.cors-allowed-origins` when the UI is served elsewhere |
| Failed logins | Account locked for 15 minutes after 5 failures; 50 failures per IP | `eh.platform.security.*`; behind a proxy, configure forwarded headers first (section 5) |

## 8. Retention and limits

Data that keeps growing has a retention period and is cleaned up by scheduled jobs on the platform:

| Data | Default | Setting |
|---|---|---|
| Real-time data | 90 days (monthly tables dropped) | `eh.data.rtd-retention-days` |
| Minute data | 400 days (monthly tables dropped) | `eh.data.minute-retention-days` |
| Other data, field device info | 400 days | `eh.data.other-retention-days` |
| Hourly and daily data | Kept | — |
| Frames from temporary captures | 24 hours after the capture ends | `eh.hj212.raw-capture-retention` |
| Audit and login logs | 180 days | `eh.platform.retention.*` |
| Notification records | 90 days | `eh.platform.notify.record-retention-days` |
| Forwarding queue: sent / dead letters | 3 days / 30 days | `eh.integration.forward.sent-retention` / `dead-retention` |
| Push per-minute statistics | 7 days | `eh.integration.push.stats-retention-days` |
| AI call and tool logs | 30 days | `eh.ai.log-retention-days` |
| Patrol reports | 90 days | `eh.ai.patrol.retention-days` |

<!-- Retention and limit settings added by the fix tasks go here once merged -->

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
