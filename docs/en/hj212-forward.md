[简体中文](../hj212-forward.md) | English

# HJ 212 forwarding

Forward unit data to one or more upper HJ 212 platforms (provincial, municipal or national monitoring platforms, or another vendor's platform). Configure it under Integration → HJ 212 forwarding; changes take effect on save, no restart needed.

Upper platforms and bindings are shared by the whole platform: only the super administrator can create, change or delete them, resend or retry. Users limited to an organization scope (with `forward:view`) see forwarding only for their own units, without upper platform names or error messages.

## 1. Concepts

- **Upper platform**: address, port, forwarding mode, target version, encryption, data types, whether to wait for replies, heartbeat interval.
- **Binding**: which unit is forwarded to which upper platform. In rebuild mode each binding holds the MN, access password, key, ST and factor filter assigned by the upper platform. A unit can be bound to several upper platforms.
- **Forwarding queue**: one row per frame to send, sent in data-time order, with the states pending, sent, acknowledged, failed (to retry) and dead.

## 2. Two modes

| | Pass-through (RAW) | Rebuild (REBUILD) |
|---|---|---|
| MN, access password, ST | The unit's own | Those assigned by the upper platform |
| Version | Follows the unit | Rebuilt in the target version (2017 / 2025) |
| Encryption | Encrypted frames from the unit are re-encrypted with the unit's current key | With a 2025 target and encryption on, encrypted with the upper platform's key from the binding |
| Factors | Unchanged | Factor filter, code mapping; 2005 units converted to the new codes automatically |
| Resend by time range | No | Yes |
| Key change from the upper platform (1014) | Not handled | Handled |

- **Pass-through** forwards only uplink frames that passed the password check and have a valid CRC. Frames in the queue have the password masked as `******` and filled back in on sending; every other byte is untouched and the CRC stays the same. The platform does not keep the original ciphertext of encrypted frames, so it re-encrypts them with the unit's current key.
- **Rebuild** uses a new QN for every send and splits data segments longer than 1024 bytes as the standard requires. Encryption applies only to the commands the standard says must be encrypted (6.4.4); length and CRC are computed over the plaintext. A 2017 target cannot be encrypted.

## 3. Data types

| Type | CN |
|---|---|
| Real-time | 2011 |
| Minute | 2051 |
| Hourly | 2061 |
| Daily | 2031 |
| Other | Remaining uplink 2xxx (2013, 2021, 2041, 2052, 2062, 2081, 2111 …) plus 3015, 3019, 3020 |

Replies, heartbeats, key and parameter commands are not forwarded. Choose data types on the upper platform; a binding may narrow them further (the intersection is used).

## 4. Cross-version conversion (rebuild)

When the unit's version differs from the target version:

| Direction | Data flags | Fields and commands |
|---|---|---|
| 2017 / 2005 → 2025 | B (communication fault) → D; S (manually set value) → D, reported as invalid rather than passed off as valid; N, F, M, D, C, T unchanged | — |
| 2025 → 2017 | Td → D; St, Stc, Sth, Sd, Sr, B (banked boiler) → F; others unchanged | Fields starting with Wc or Raw and CompleteTime are dropped; CNs that exist only in 2025 (2013, 2052, 2062, 2111) are not forwarded |

- Two- or three-digit factor codes from 2005 units are converted to 2017 / 2025 codes per Annex B (water and gas told apart by the unit's ST); a code mapping in the binding takes precedence.
- Statistics resent from the local database or returned for history requests come from DECIMAL columns, so trailing zeros are dropped (`25.60` is sent as `25.6`).

## 5. Replies, retries and resends

- **Wait for replies** (on by default): the reply bit in Flag is set and each frame waits for 9014 or 9013 from the upper platform; every split packet must be acknowledged. On timeout (10 seconds by default) the frame is resent unchanged, twice by default. A round without acknowledgement counts as a failure and is retried with backoff (from 10 seconds, doubling, up to 10 minutes); after the maximum number of rounds (10 by default) it becomes a dead letter. Without waiting, a frame counts as sent once written.
- **Order**: each binding has one frame awaiting acknowledgement at a time, sent in data-time order. Once a frame fails and backs off, later data goes out ahead of it.
- **Outages**: data backs up in the queue during an outage (up to 100,000 rows by default; beyond that the oldest are dropped and counted) and is resent in time order on reconnect. Reconnects back off from 2 to 60 seconds.
- **RF=1**: resent data (backlog after an outage, manual retry, resend by time range, data the platform backfilled from the unit) carries RF=1 when the target is 2025. 2017 has no such field; the frame just gets a new QN.
- **Resend by time range**: on a rebuild upper platform, click Resend and choose a time range, data types and units; frames are rebuilt from the local database and queued, up to 50,000 at a time. The range may be at most 31 days for real-time, minute and other data, 1 year for hourly and 5 years for daily data; longer ranges return 400. Field device info (3020, 3019) is not included.
- **Heartbeat**: with a 2025 target, 9015 is sent at the configured interval, 60 seconds by default. When waiting for replies with a heartbeat interval above 0, the link is dropped and reconnected if nothing arrives from the upper platform for a little over three heartbeat intervals. 2017 has no heartbeat: an upper platform rebuilt to 2017 defaults to 0 when no interval is given, and the console also fills in the default by mode and target version when creating one. **For 2017 targets keep it at 0**, otherwise a quiet link is treated as idle and reconnected.

## 6. Requests from the upper platform

Towards the upper platform, env-hub acts as the field device. Requests are checked for MN and access password first (unknown MN → QnRtn=4, wrong password → QnRtn=3), then:

| From the upper platform | What env-hub does |
|---|---|
| 2051 / 2061 / 2031 history request | Replies 9011, sends frames built from the local database (up to 5,000), then 9012: ExeRtn=1 with data, 100 without, 3 for invalid time conditions. The record limit is `eh.integration.forward.extract-max-rows`; ranges longer than the limit (31 days for minute, 1 year for hourly, 5 years for daily data) count as invalid time conditions |
| 1011 read field time | Replies with the platform's current time (Beijing time) |
| 1014 new key (rebuild mode) | Saves the new key and replies 9012; the old key is kept for 24 hours for late frames |
| Anything else | Replies 9011 QnRtn=2 (rejected); **not passed on to the unit** |

- Each link handles one history request at a time; a request arriving while the previous one is still being answered gets 9011 QnRtn=2. Each upper platform handles at most 8 requests at a time (`eh.integration.forward.max-upstream-requests`), and extra ones also get QnRtn=2, so the upper platform simply asks again later.
- A 1014 from the upper platform is accepted only in rebuild mode with a 2025 target, and only when the frame is encrypted with the current upper key; a plain-text 1014 gets 9011 QnRtn=2.

env-hub does not request key changes from the upper platform.

## 7. Link status and troubleshooting

- Each upper platform card shows the connection state, backlog, frames forwarded and failed today and the last success. The overview page and the platform monitor show forwarding links too, and a forwarding-down alarm can be configured.
- **Connection test**: opens a separate connection. With a 2025 target and at least one binding, it sends a 9015 under the first binding's identity and waits for 9013; otherwise it only tests the TCP connection.
- In the forwarding queue, Frame shows the data segment sent (password masked); failed and dead rows can be retried by hand.
- Sent and acknowledged rows are kept 3 days by default, dead letters 30 days (`eh.integration.forward.*`).
- Outbound address check: loopback and link-local addresses are blocked by default, private networks allowed; see section 7 of [deployment](deployment.md).

## 8. API

`/api/v1/forward/**`, permissions `forward:view` (read) and `forward:manage` (change):

| Endpoint | Description |
|---|---|
| `GET/POST /targets`, `GET/PUT/DELETE /targets/{id}` | Upper platforms; see below for address changes |
| `POST /targets/{id}/test` | Connection test |
| `POST /targets/{id}/replay` | Resend by time range, `{dauIds?, dataTypes, begin, end}` |
| `GET /summary` | Link summary |
| `GET/POST /bindings`, `GET/PUT/DELETE /bindings/{id}` | Bindings; on update, omit the password or key to keep it, send an empty string to clear it |
| `GET /outbox`, `GET /outbox/counts`, `GET /outbox/{id}` | Forwarding queue |
| `POST /outbox/{id}/retry` | Retry by hand |

When an upper platform's host or port changes:

- In rebuild mode, the upper passwords and keys in its bindings cannot be reused for the new address. The request must carry `clearSecrets: true` to clear them; those bindings are then disabled, and the secrets are entered again one by one. Without it the request returns 400.
- Pass-through forwards the unit's original frames, which carry the unit's own access password. If bindings exist, the request must carry `confirmRawRedirect: true` to confirm the new address can be trusted. Without it the request returns 400.
- The edit dialog in the console shows these warnings with a checkbox.
