[简体中文](../mcp.md) | English

# MCP Server

env-hub exposes its query and command capabilities as [MCP](https://modelcontextprotocol.io) (Model Context Protocol) tools. Claude Desktop, Cursor and other MCP clients, or your own agent, can look up sites, data and alarms, run access diagnosis, and propose commands or alarm handling that a person then confirms in the platform.

## 1. Enabling

```yaml
eh:
  ai:
    enabled: true      # master switch for AI, off by default
    # mcp:
    #   enabled: true  # MCP switch, on by default (requires the master switch)
```

MCP itself needs no model: tool results come from the platform's rules and data, and the caller's own model does the understanding and conversation.

## 2. Connecting

- URL: `http(s)://<platform host>:8087/mcp`, Streamable HTTP transport (POST one JSON-RPC message, get JSON back). Supported protocol versions: 2025-11-25, 2025-06-18, 2025-03-26.
- Authentication: `Authorization: Bearer ehm_...`.

Client configuration (the same for Claude Desktop, Cursor and others):

```json
{
  "mcpServers": {
    "env-hub": {
      "type": "http",
      "url": "http://192.168.1.10:8087/mcp",
      "headers": { "Authorization": "Bearer ehm_xxxxxxxx" }
    }
  }
}
```

## 3. Access keys

Create keys under AI Assistant → Model settings → MCP keys (permission `mcp:manage`; using a key also requires its creator to hold `ai:use`, so someone with only `mcp:manage` can create keys whose calls are rejected):

| Item | Description |
|---|---|
| Organization | The key reaches only this organization and its children; leave it empty for all organizations (super administrators only) |
| Allow writes | Off by default, in which case only read-only tools are listed |
| Expiry | Empty means no expiry |

- Keys look like `ehm_` + 43 characters and are **shown only once**, on creation; only a hash is stored.
- A key acts with the **creator's current permissions**, limited to the bound organization and its children, never beyond the creator's own scope. This is checked on every request: if the creator is disabled, no longer covers the bound organization, or the key has expired, authentication fails (401); if the creator no longer holds `ai:use`, the request is refused (403).
- A deleted key stops working immediately on this node.
- Browser requests (with an Origin header) must match `eh.ai.mcp.allowed-origins`, which allows nothing by default; command-line and desktop clients send no Origin and are unaffected.

## 4. Tools

| Tool | Purpose | Read / write | Permission |
|---|---|---|---|
| `search_sites` | Find sites by keyword and type; returns site ID, organization, online state | Read | `site:view` |
| `site_latest` | Latest value, converted value, flag and limit state of each factor at a site | Read | `monitor:view` |
| `query_history` | History of one factor at one site (real-time / minute / hour / day) with statistics | Read | `data:view` |
| `query_alarms` | Alarms by state, type, site and time | Read | `alarm:view` |
| `device_status` | Unit online state, connections, version, encryption, key expiry (fingerprint only), last data, clock offset, online history | Read | `dau:view` |
| `recent_frames` | Recent raw frames (encrypted ones decrypted), passwords and keys masked | Read | `raw:view` |
| `data_validity` | Monthly transmission rate, valid rate and other completeness figures | Read | `validity:view` |
| `forward_links` | State of HJ 212 forwarding and push links (push links also need `push:view`; users limited to an organization scope get states and counts only, without link names or details) | Read | `forward:view` |
| `command_records` | Command history | Read | `command:view` |
| `diagnose_access` | Access diagnosis: why no data arrives, why frames cannot be decrypted… | Read | `dau:view` |
| `explain_frame` | Segment-by-segment frame explanation (no keys accepted) | Read | `tool:use` |
| `analyze_anomaly` | Data anomaly analysis: instrument problem or real change in emissions | Read | `data:view` |
| `send_command` | Send an HJ 212 command to a unit (MN assignment, key change and password change are excluded) | Write, needs confirmation | `command:send` |
| `handle_alarm` | Acknowledge or close an alarm, optionally with a remark | Write, needs confirmation | `alarm:handle` |

Tool results are masked before they are returned (access passwords, keys, tokens …) and capped at 8,000 characters each.

## 5. Writes need human confirmation

When MCP calls a write tool, **nothing is executed**. A pending action is created and the reply reads "pending action #id created".

- The creator of the key is the requester; the action expires after 30 minutes by default (`eh.ai.action.ttl`).
- Review and handle them on the Pending actions tab under AI Assistant → AI assistant: open an action to see its parameters, adjust the command parameters or alarm remark if needed, then confirm or reject. While actions are pending, the AI assistant menu item and the floating button in the bottom-right corner show their count.
- The requester or anyone with `ai:manage` can confirm or reject it (users limited to an organization scope only for requesters within that scope); confirmation re-checks the confirmer's permissions and data scope.
- An action that was executing when the process stopped is marked failed ("execution interrupted") at the next startup and is not run again.
- The API works too: `GET /api/v1/ai/actions?status=PENDING` to list, `POST /api/v1/ai/actions/{id}/confirm` to confirm, `POST /api/v1/ai/actions/{id}/reject` to reject.
- Creation, confirmation and rejection are all audited.

## 6. Troubleshooting

| Symptom | Cause |
|---|---|
| 503 | `eh.ai.enabled` or `eh.ai.mcp.enabled` is off |
| 401 | No key, wrong or expired key, or the creator is disabled |
| 403 | The browser's Origin is not in `allowed-origins`, or the key's creator no longer holds `ai:use` |
| 400 | The client's `MCP-Protocol-Version` is not supported |
| No write tools listed | The key does not allow writes |
| A tool says permission denied | The key's creator lacks that permission |
