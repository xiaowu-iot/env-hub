简体中文 | [English](en/mcp.md)

# MCP Server

env-hub 把查询和命令能力以 [MCP](https://modelcontextprotocol.io)（Model Context Protocol）工具的形式开放出来，Claude Desktop、Cursor 等支持 MCP 的客户端，或者你自己写的 Agent，都可以直接查站点、查数据、查报警、做接入诊断，需要时提出下发命令或处理报警（要人在平台里确认）。

## 1. 开启

```yaml
eh:
  ai:
    enabled: true      # AI 总开关，默认关闭
    # mcp:
    #   enabled: true  # MCP 开关，默认开（前提是上面的总开关开着）
```

MCP 本身不需要配模型：工具的结果都由平台的规则和数据算出来，调用方自己的模型负责理解和对话。

## 2. 接入

- 地址：`http(s)://<平台地址>:8087/mcp`，传输方式是 Streamable HTTP（POST 一条 JSON-RPC 消息，返回 JSON）。支持的协议版本：2025-11-25、2025-06-18、2025-03-26。
- 认证：`Authorization: Bearer ehm_...`。

客户端配置（Claude Desktop、Cursor 等写法相同）：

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

## 3. 访问密钥

在后台「智能助手 → 模型设置 → MCP 密钥」创建（权限 `mcp:manage`；用密钥调用时创建人还要有 `ai:use`：有 `mcp:manage`、没有 `ai:use` 的人也能建密钥，但用它调用会被拒绝）：

| 项 | 说明 |
|---|---|
| 组织 | 密钥只能访问这个组织及下级的数据；不选表示全部组织，只有超级管理员能建 |
| 允许写操作 | 默认不允许，这时工具列表里只有只读工具 |
| 有效期 | 不填表示不过期 |

- 密钥格式 `ehm_` + 43 个字符，**只在创建时显示一次**，库里只存哈希。
- 密钥按**创建人当前的权限点**执行，数据范围是绑定的组织及下级，不会超过创建人自己的范围。每次请求都会重新检查：创建人被停用、组织调整后不再覆盖绑定组织、密钥过期，认证失败（401）；创建人已经没有 `ai:use`，拒绝（403）。
- 删除密钥后，本节点立即失效。
- 浏览器发来的请求（带 Origin 头）必须在 `eh.ai.mcp.allowed-origins` 里，默认一个都不放行；命令行和桌面客户端不带 Origin，不受影响。

## 4. 工具

| 工具 | 用途 | 读 / 写 | 需要的权限点 |
|---|---|---|---|
| `search_sites` | 按关键字和类型查站点，返回站点 ID、组织、在线情况 | 只读 | `site:view` |
| `site_latest` | 站点各因子的最新值、折算值、标记、是否超限 | 只读 | `monitor:view` |
| `query_history` | 单站单因子的历史数据（实时 / 分钟 / 小时 / 日）和统计 | 只读 | `data:view` |
| `query_alarms` | 按状态、类型、站点、时间查报警 | 只读 | `alarm:view` |
| `device_status` | 数采仪在线、连接、版本、加密、密钥到期（只给指纹）、最后上报、时钟偏差、上下线 | 只读 | `dau:view` |
| `recent_frames` | 最近收发的原始报文（加密的给明文），密码和密钥已打码 | 只读 | `raw:view` |
| `data_validity` | 某月的传输率、有效率等完整性指标 | 只读 | `validity:view` |
| `forward_links` | HJ 212 转发和推送目标的链路状态（推送部分另要 `push:view`；受组织范围限制的只给状态和数字，不给链路名称和说明） | 只读 | `forward:view` |
| `command_records` | 命令下发记录 | 只读 | `command:view` |
| `diagnose_access` | 接入诊断：为什么不上数、为什么解不开密文…… | 只读 | `dau:view` |
| `explain_frame` | 报文逐段解读（不接收密钥） | 只读 | `tool:use` |
| `analyze_anomaly` | 数据异常研判：仪器问题还是真实排放变化 | 只读 | `data:view` |
| `send_command` | 给数采仪下发 HJ 212 命令（赋码、换钥、改访问密码不开放） | 写，要确认 | `command:send` |
| `handle_alarm` | 确认或关闭报警，可带备注 | 写，要确认 | `alarm:handle` |

工具结果在返回前统一打码（访问密码、密钥、令牌等），单个结果最长 8000 字符。

## 5. 写操作要人确认

MCP 调用写工具时**不会直接执行**，只生成一条「待确认动作」，返回「已生成待确认动作 #id」。

- 动作的发起人是密钥的创建人，默认 30 分钟内有效（`eh.ai.action.ttl`）。
- 在后台「智能助手 → AI 助手 → 待确认动作」页签里查看和处理：点开看参数，可以改命令参数、报警备注，然后确认或拒绝。有待确认动作时，菜单里的「AI 助手」和右下角的悬浮入口会显示个数。
- 发起人本人或有 `ai:manage` 的人可以确认或拒绝（受组织范围限制的只能处理本组织范围内用户发起的），确认时按确认人的权限和数据范围重新检查。
- 执行时进程退出的动作，下次启动时标成失败（原因「执行中断」），不会重新执行。
- 也可以用接口处理：`GET /api/v1/ai/actions?status=PENDING` 查看，`POST /api/v1/ai/actions/{id}/confirm` 确认，`POST /api/v1/ai/actions/{id}/reject` 拒绝。
- 生成、确认、拒绝都记审计。

## 6. 排查

| 现象 | 原因 |
|---|---|
| 503 | `eh.ai.enabled` 或 `eh.ai.mcp.enabled` 没开 |
| 401 | 没带密钥、密钥错误或过期、创建人被停用 |
| 403 | 浏览器请求的 Origin 不在 `allowed-origins` 里，或者密钥创建人已经没有 `ai:use` |
| 400 | 客户端的 `MCP-Protocol-Version` 不在支持的版本里 |
| 工具列表里没有写工具 | 密钥没勾「允许写操作」 |
| 工具返回没有权限 | 密钥创建人缺对应的权限点 |
