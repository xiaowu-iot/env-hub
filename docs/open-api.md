简体中文 | [English](en/open-api.md)

# 开放接口

给行业系统、报表系统、大屏等第三方用的 REST 接口：查站点、数采仪、最新数据、历史数据、完整性、报警，有指令权限的令牌还可以下发命令。路径 `/open/v1/**`，返回格式和后台接口一样（`{code, message, data}`），时间用 ISO-8601。

## 1. 令牌

在后台「数据互联 → 开放接口」创建令牌（权限 `openapi:manage`）：

| 项 | 说明 |
|---|---|
| 权限 | **只读**：站点、数采仪、数据、完整性、报警；**指令**：只读加下发命令（创建人自己要有 `command:send`） |
| 组织 | 令牌只能看这个组织及下级的数据；不选表示全部组织，只有超级管理员能建 |
| 限流 | 每分钟请求数，默认 600（`eh.integration.open-api.default-rate-limit`） |
| IP 白名单 | 逗号分隔的 IP 或 CIDR，空表示不限 |
| 有效期 | 不填表示不过期 |

- 令牌格式 `eho_` + 43 个字符，**只在创建或重新生成时显示一次**，库里只存哈希。忘了就重新生成，旧令牌立即失效。
- 重新生成等于拿到一个新令牌：指令权限的令牌，只有自己有 `command:send` 的人才能重新生成。
- 令牌的调用按「`openapi:令牌名`」记审计，数据权限和后台用户一样过滤。
- 平台在反向代理后面时要配好转发头（见 [部署](deployment.md) 第 5 节），否则 IP 白名单看到的是代理的地址。

请求时二选一：

```
Authorization: Bearer eho_xxxxxxxx
X-Api-Token: eho_xxxxxxxx
```

## 2. 接口

| 接口 | 说明 |
|---|---|
| `GET /open/v1/sites?keyword&siteType&page` | 站点列表 |
| `GET /open/v1/daus?siteId&keyword&page` | 数采仪列表 |
| `GET /open/v1/data/latest?siteIds=1,2` | 各站点最新数据，带状态 OK / OVER（超标）/ FLAG（标记异常）/ OFFLINE |
| `GET /open/v1/data/{period}?siteId&factorCodes&begin&end&page` | 历史数据，period 取 `rtd`、`minute`、`hour`、`day`；一次的时间跨度上限：实时 7 天、分钟 31 天、小时 1 年、日 5 年；新的在前 |
| `GET /open/v1/validity?siteId&month=2026-12` | 数据完整性日历（每小时有效、无效、缺数、停运） |
| `GET /open/v1/alarms?status&begin&end&page` | 报警，status 取 OPEN / ACKED / CLOSED |
| `POST /open/v1/commands` | 下发命令（指令令牌）：`{"mn": "...", "cn": "1011", "params": {}, "timeoutSec": 60}`，也可以用 `dauId` 代替 `mn`；返回 `commandId` |
| `GET /open/v1/commands/{id}` | 命令结果：SENT / ACCEPTED / REJECTED / RECEIVING / SUCCESS / NO_DATA / FAILED / TIMEOUT |

- 数采仪不在线时下发返回 409；MN 不存在和不在令牌范围内一样返回 404。
- 命令参数按 HJ 212 字段名写，时间用 ISO-8601，比如 2061 提取小时数据：`{"BeginTime": "2026-12-11T00:00:00+08:00", "EndTime": "2026-12-11T06:00:00+08:00"}`。各命令的参数和后台「命令中心」的表单一致。
- 赋码（1002）、换钥（1014）、改访问密码（1072）要同步台账，不能从这里发，请在后台的数采仪台账里操作。
- 接口的完整参数和返回结构见 Swagger：`/swagger-ui.html`（「开放接口」分组）。

## 3. 例子

```bash
TOKEN=eho_xxxxxxxx
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:8087/open/v1/data/latest"
curl -s -H "Authorization: Bearer $TOKEN" \
  "http://localhost:8087/open/v1/data/hour?siteId=1868...&factorCodes=w01018,w00000&begin=2026-12-10T00:00:00Z&end=2026-12-11T00:00:00Z"
```

## 4. 错误码

| 错误码 | HTTP | 含义 |
|---|---|---|
| 40201 | 401 | 缺少令牌 |
| 40202 | 401 | 令牌无效或已停用 |
| 40203 | 401 | 令牌已过期 |
| 40204 | 403 | 来源 IP 不在白名单 |
| 40205 | 429 | 超过限流 |
| 40206 | 403 | 令牌没有下发命令的权限 |

## 5. 别的取数方式

- 要「数据一到就推过来」用 [数据推送](push.md)（Webhook / MQTT / Kafka）。
- 要按 HJ 212 报文转给上级平台用 [HJ 212 转发](hj212-forward.md)。
- 要让 Agent 直接查询和操作用 [MCP](mcp.md)。
