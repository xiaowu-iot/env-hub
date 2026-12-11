[简体中文](../ai.md) | English

# AI and agents

Principles: **off by default, rules first, a human in the loop**. Conclusions are computed by rules and the protocol library; the model only explains them in plain words and holds the conversation. Every write needs human confirmation, and nothing sent to the model contains passwords or keys.

## 1. Enabling and connecting a model

```yaml
eh:
  ai:
    enabled: true
```

Then add a model under AI Assistant → Model settings (permission `ai:manage`). Models are shared by the whole platform: only the super administrator can add, change, delete, set the default or test them; administrators limited to an organization scope can only view them:

| Item | Description |
|---|---|
| Protocol | **OpenAI-compatible** (Qwen, DeepSeek, Zhipu, Kimi, Ollama, vLLM …) or **Claude** (Anthropic Messages API) |
| Base URL | Up to `/v1` for OpenAI-compatible APIs; may be left empty for Claude to use the official endpoint |
| Model name, API key | The key is encrypted with the master key; the UI shows only a fingerprint. Local models such as Ollama may have no key |
| Temperature, max output, timeout | The timeout covers the whole call, 60 seconds by default |

- Several models can be configured, one of them the default. After saving, Test sends one message to check the connection.
- Model addresses may not point to local or private addresses by default; allow local or internal models with `eh.ai.outbound.allowed-hosts: [localhost, 127.0.0.1]`.
- At most 4 model calls run at once by default (`eh.ai.model.max-concurrency`), the rest queue; timeouts, 429 and 5xx are retried.
- Call logs record only purpose, model, duration, tokens and outcome, never prompts or full answers; kept 30 days by default.

## 2. Features

| Feature | Where | Without a model | With a model |
|---|---|---|---|
| Frame explanation | Frame tools → AI explain | Rule-based breakdown: version, length, CRC, separators, DataTime meaning, ST / CN, encryption, version differences | Adds a narrative |
| Access diagnosis | Unit ledger | Causes, evidence and fixes from state, recent frames, online history, commands, keys and the unregistered list: no data, cannot decrypt, lost split packets, clock offset, gaps… | Adds a narrative |
| Data anomaly analysis | Site details (trends, data table) | Constant values, jumps, flags, field device info and same-site process parameters, leaning towards "instrument / process change / uncertain" with evidence | Adds a narrative |
| Platform assistant | AI Assistant → AI assistant | Not available | Ask about sites, data, alarms and units in natural language; commands and alarm handling come as confirmation cards |
| Ops patrol | AI Assistant → Ops patrol | Daily scheduled checks: online rate, offline units, expiring or mismatched keys, clocks, missing data, forwarding links and backlog, open alarms, pending activations and unregistered units, with suggested actions | Adds a narrative |
| MCP Server | `/mcp` | Available (results come from rules) | — |

- Ops patrol ignores the AI master switch and runs even when AI is off; schedule and thresholds are under `eh.ai.patrol.*`.
- The model is told to state only facts present in the conclusion and invent nothing; narratives follow the user's language. `narrativeByModel` in the response tells whether the model or the rules wrote it.
- Access diagnosis and anomaly analysis results are archived for later review.

## 3. What is sent to the model

- **Masking**: user messages, tool results and the conclusions used for narratives are masked before they reach the model: values of `PW=`, `NewPW=`, `SK=`, `NewSK=`, `key=` and similar, and JSON fields named password, secret, token, apiKey, authorization and the like, all become `******`.
- A 2025 key entered for frame explanation is used only to decrypt; it is neither stored nor sent to the model.
- Unit status includes only key fingerprints; the recent-frames tool strips access passwords and then masks again.
- Each assistant turn tells the model the current time, time zone and the user's display name; patrol narratives include findings such as site names and MNs.
- Masking recognizes fixed patterns only. A password written in prose (for example "the password is 123456") is not caught, so please don't.

## 4. Writes need human confirmation

When the assistant or MCP calls a write tool (`send_command`, `handle_alarm`), only a pending action is created:

- In the assistant a confirmation card appears; you may edit the allowed fields (command parameters, alarm remark), then confirm or reject (optionally with a reason).
- The Pending actions tab on the AI assistant page lists every action awaiting confirmation, including those created over MCP; while actions are pending, the menu and the floating button in the bottom-right corner show their count.
- Only the requester or someone with `ai:manage` can act on it (users limited to an organization scope only for requesters within that scope); confirmation re-checks the confirmer's permissions and data scope.
- Actions expire after 30 minutes by default (`eh.ai.action.ttl`); handled and expired actions are kept for 90 days (`eh.platform.retention.ai-action-days`).
- An action that was executing when the process stopped (restart or crash) is marked failed with the reason "execution interrupted" at the next startup and is not run again automatically, so a command is never sent twice.
- MN assignment, key change and password change are not available to AI.
- Creation, confirmation and rejection are audited, and tool calls have their own log.

## 5. Assistant limits

| Item | Default | Setting |
|---|---|---|
| Model calls per turn | 8 | `eh.ai.agent.max-steps` |
| Token budget per turn | 200,000 | `eh.ai.agent.token-budget` |
| Time per turn | 5 minutes | `eh.ai.agent.timeout` |
| History messages sent to the model | 40 | `eh.ai.agent.history-messages` |
| Characters of one tool result shown to the model | 8,000 | `eh.ai.agent.tool-result-max-chars` |

## 6. Permissions

`ai:use` to use the assistant and AI assist features; `ai:manage` for models (changes are reserved for the super administrator), the call logs and handling other people's pending actions; `mcp:manage` for MCP keys; `patrol:view` / `patrol:manage` to view / handle ops patrol. Each assistant and MCP tool also requires the permission of its business area, see section 4 of [MCP](mcp.md).
