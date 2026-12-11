[简体中文](../push.md) | English

# Data push

Push platform events (real-time data, statistics, alarms, online / offline …) to Webhook, MQTT or Kafka by subscription. Configure it under Integration → Data push; changes take effect on save.

Push targets and subscriptions are shared by the whole platform: only the super administrator can create, change, delete or redeliver them. Users limited to an organization scope (with `push:view`) see only the subscriptions, delivery records and dead letters related to their own sites, without target names or error messages.

## 1. Targets

| Type | Main settings |
|---|---|
| Webhook | `url` (http / https), extra headers, signing `secret`, timeout (5 seconds by default), batch mode |
| MQTT 3.1.1 | `brokerUrl` (tcp:// ssl:// ws:// wss://), clientId, username and password, topic template (default `eh/{mn}/{type}`, with `{mn}`, `{type}`, `{siteId}`), QoS (1 by default), retained |
| Kafka | `bootstrapServers`, `topic`, extra producer properties; the message key is the MN; acks=all, idempotence and lz4 compression by default. Only clusters listed in `eh.integration.push.kafka-allowed-servers` can be used; without that setting Kafka targets cannot be created |

Each target can also have a rate limit (messages per second) and a maximum number of delivery attempts (10 by default).

- Passwords, signing secrets, webhook header values and everything after the question mark in a webhook URL (often `?token=`) are stored encrypted; the API returns `******`. Webhook URLs may not contain a user name or password.
- When editing, leaving `******` as it is keeps the old value. **If the address changes (scheme, host or port), all of them must be entered again**, otherwise saving returns 400; testing a saved target against a new address likewise needs them re-entered.

## 2. Subscriptions

- **Event types**: `session.online`, `session.offline`, `data.rtd`, `data.stat`, `data.other`, `site.info`, `command.update`, `device.pending`, `activation.request`, `key`, `raw`, `alarm.raised`, `alarm.updated`, `alarm.closed`.
- **Site scope**: all / an organization (including children) / chosen sites, limited to your own data scope.
- **Factors**: which factors to include, empty for all; **periods**: minute / hour / day, for `data.stat` only.
- **Filters**: `{field, op, value}`, all must match; op is one of EQ, NE, GT, GE, LT, LE, IN, NOT_IN, CONTAINS, EXISTS, NOT_EXISTS.
- Preview before saving: one real record rendered through the subscription and template.

## 3. Messages

The default is standard JSON:

```json
{
  "id": "1868...",
  "type": "data.rtd",
  "occurredAt": "2026-12-11T01:30:00Z",
  "device": {"mn": "888888800000000000000001", "dauId": "1868...", "siteId": "1868...", "siteName": "Outlet 1", "orgId": "1"},
  "data": {
    "version": "2017",
    "dataTime": "2026-12-11T01:30:00Z",
    "refill": false,
    "values": {"w01018": {"Rtd": "25.6", "Flag": "N"}}
  }
}
```

- `id` stays the same on redelivery; receivers should deduplicate by it (delivery is at least once). 64-bit IDs are always strings.
- Monitoring values keep the original string from the frame, so no precision is lost.
- PW, NewPW and NewSK in raw frames are always masked; key events carry only creation and expiry times.
- Sample `data` for every type: `GET /api/v1/push/data-types`.

**Templates**: field mapping (rename, nest, constants, decimals), time format (ISO UTC, with offset, `yyyy-MM-dd HH:mm:ss`, epoch milliseconds / seconds), time zone and naming style (camel / snake / pascal).

## 4. Webhook signatures

With a `secret` configured, every request carries:

- `X-EH-Timestamp`: Unix seconds
- `X-EH-Signature`: `sha256=` + lowercase hex of HMAC-SHA256(secret, `timestamp + "." + raw body`)

Receivers should check that the timestamp is within ±5 minutes, verify against the raw bytes received, and compare in constant time. Single-message requests also carry `X-EH-Message-Id`; in batch mode the body is a JSON array and `X-EH-Batch-Size` is set.

## 5. Reliable delivery

- Each target has an in-memory queue. A failed message is retried twice in place, then stored and retried with backoff (from 1 second, doubling, up to 10 minutes) until the attempt limit, after which it becomes a dead letter.
- Webhook: 2xx succeeds; 408, 429, 5xx, timeouts and connection errors are retried; other 4xx go straight to dead letters.
- Circuit breaker: after 5 consecutive failures the target pauses for 30 seconds, doubling each time up to 5 minutes; messages are stored meanwhile.
- Dead letters can be redelivered one by one or by time range, and are kept for 30 days by default (`eh.platform.retention.push-dead-days`).
- **Replay by time range**: choose a subscription and a time range to push historical `data.rtd` and `data.stat` again (up to 31 days and 50,000 messages); replayed messages carry `data.replay: true`.

## 6. API

`/api/v1/push/**`, permissions `push:view` and `push:manage`: targets `/targets` (with `/test`, `/enable`, `/disable`, `/stats`, `/failures`), subscriptions `/subscriptions` (with `/preview`), replay `/replay`, delivery log `/outbox`, dead letters `/dead-letters`. Full details in Swagger (`/swagger-ui.html`).
