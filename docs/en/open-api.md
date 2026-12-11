[简体中文](../open-api.md) | English

# Open API

A REST API for business systems, reporting tools and dashboards: sites, units, latest data, history, completeness and alarms, plus sending commands with a command token. Paths are `/open/v1/**`, responses use the same envelope as the console API (`{code, message, data}`), and times are ISO-8601.

## 1. Tokens

Create tokens under Integration → Open API (permission `openapi:manage`):

| Item | Description |
|---|---|
| Scope | **Read-only**: sites, units, data, completeness, alarms; **Command**: read-only plus sending commands (the creator must have `command:send`) |
| Organization | The token sees only this organization and its children; leave it empty for all organizations (super administrators only) |
| Rate limit | Requests per minute, 600 by default (`eh.integration.open-api.default-rate-limit`) |
| IP allowlist | Comma-separated IPs or CIDRs, empty for no restriction |
| Expiry | Empty means no expiry |

- Tokens look like `eho_` + 43 characters and are **shown only once**, on creation or regeneration; only a hash is stored. If you lose one, regenerate it; the old token stops working immediately.
- Regenerating hands out a new token, so a command-scope token can be regenerated only by someone who holds `command:send` themselves.
- Calls are audited as `openapi:<token name>` and filtered by data scope like console users.
- Behind a reverse proxy, configure forwarded headers (see [deployment](deployment.md) section 5), otherwise the allowlist sees the proxy's address.

Send the token either way:

```
Authorization: Bearer eho_xxxxxxxx
X-Api-Token: eho_xxxxxxxx
```

## 2. Endpoints

| Endpoint | Description |
|---|---|
| `GET /open/v1/sites?keyword&siteType&page` | Sites |
| `GET /open/v1/daus?siteId&keyword&page` | Units |
| `GET /open/v1/data/latest?siteIds=1,2` | Latest data per site, with state OK / OVER (exceeded) / FLAG (abnormal flag) / OFFLINE |
| `GET /open/v1/data/{period}?siteId&factorCodes&begin&end&page` | History; period is `rtd`, `minute`, `hour` or `day`; maximum span per request: 7 days real-time, 31 days minute, 1 year hourly, 5 years daily; newest first |
| `GET /open/v1/validity?siteId&month=2026-12` | Completeness calendar (each hour valid, invalid, missing or stopped) |
| `GET /open/v1/alarms?status&begin&end&page` | Alarms; status is OPEN / ACKED / CLOSED |
| `POST /open/v1/commands` | Send a command (command token): `{"mn": "...", "cn": "1011", "params": {}, "timeoutSec": 60}`; `dauId` may replace `mn`; returns `commandId` |
| `GET /open/v1/commands/{id}` | Command result: SENT / ACCEPTED / REJECTED / RECEIVING / SUCCESS / NO_DATA / FAILED / TIMEOUT |

- Sending to an offline unit returns 409; an unknown MN and one outside the token's scope both return 404.
- Command parameters use HJ 212 field names with ISO-8601 times, for example a 2061 hourly history request: `{"BeginTime": "2026-12-11T00:00:00+08:00", "EndTime": "2026-12-11T06:00:00+08:00"}`. Parameters match the forms in the console's command center.
- MN assignment (1002), key change (1014) and password change (1072) must stay in sync with the ledger and cannot be sent here; use the unit ledger in the console.
- Full parameters and response schemas are in Swagger: `/swagger-ui.html` (Open API group).

## 3. Examples

```bash
TOKEN=eho_xxxxxxxx
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:8087/open/v1/data/latest"
curl -s -H "Authorization: Bearer $TOKEN" \
  "http://localhost:8087/open/v1/data/hour?siteId=1868...&factorCodes=w01018,w00000&begin=2026-12-10T00:00:00Z&end=2026-12-11T00:00:00Z"
```

## 4. Error codes

| Code | HTTP | Meaning |
|---|---|---|
| 40201 | 401 | Token missing |
| 40202 | 401 | Token invalid or disabled |
| 40203 | 401 | Token expired |
| 40204 | 403 | Source IP not in the allowlist |
| 40205 | 429 | Rate limit exceeded |
| 40206 | 403 | Token may not send commands |

## 5. Other ways to get data

- To receive data as soon as it arrives, use [data push](push.md) (Webhook / MQTT / Kafka).
- To pass HJ 212 frames on to upper platforms, use [HJ 212 forwarding](hj212-forward.md).
- To let agents query and act directly, use [MCP](mcp.md).
