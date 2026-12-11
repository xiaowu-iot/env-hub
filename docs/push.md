简体中文 | [English](en/push.md)

# 数据推送

把平台上的事件（实时数据、统计数据、报警、上下线……）按订阅推给 Webhook、MQTT 或 Kafka。在后台「数据互联 → 数据推送」里配置，保存即生效。

推送目标和订阅是全平台共用的配置，只有超级管理员能建、改、删、重投。受组织范围限制的用户（有 `push:view`）只看到和本组织站点相关的订阅、投递记录和死信，看不到推送链路的名称和错误信息。

## 1. 目标

| 类型 | 主要配置 |
|---|---|
| Webhook | `url`（http / https）、附加请求头、签名密钥 `secret`、超时（默认 5 秒）、批量模式 |
| MQTT 3.1.1 | `brokerUrl`（tcp:// ssl:// ws:// wss://）、clientId、用户名密码、主题模板（默认 `eh/{mn}/{type}`，可用 `{mn}`、`{type}`、`{siteId}`）、QoS（默认 1）、retained |
| Kafka | `bootstrapServers`、`topic`、额外的生产者参数；消息键是 MN，默认 acks=all、幂等、lz4 压缩。只能连 `eh.integration.push.kafka-allowed-servers` 里列出的集群，没配置时不能建 Kafka 目标 |

每个目标还可以设限速（每秒条数）和最多投递次数（默认 10）。

- 密码、签名密钥、Webhook 请求头的值、Webhook 地址里问号后面的部分（常带 `?token=`）都加密存库，接口只返回 `******`；Webhook 地址里不能带账号密码。
- 编辑时 `******` 原样保留表示不改。**改了地址（协议、主机或端口）时这些都要重新填写**，否则保存返回 400；拿已保存的目标去测新地址的连通性同样要重填。

## 2. 订阅

- **事件类型**：`session.online`、`session.offline`、`data.rtd`、`data.stat`、`data.other`、`site.info`、`command.update`、`device.pending`、`activation.request`、`key`、`raw`、`alarm.raised`、`alarm.updated`、`alarm.closed`。
- **站点范围**：全部 / 组织（含下级）/ 指定站点；只能选自己数据权限内的。
- **因子**：只推哪些因子，空表示全部；**周期**：分钟 / 小时 / 日，只对 `data.stat` 生效。
- **过滤条件**：`{field, op, value}`，多个之间是「并且」；op 有 EQ、NE、GT、GE、LT、LE、IN、NOT_IN、CONTAINS、EXISTS、NOT_EXISTS。
- 保存前可以「预览」：用一条真实数据按订阅和模板生成报文看效果。

## 3. 报文

默认是标准 JSON：

```json
{
  "id": "1868...",
  "type": "data.rtd",
  "occurredAt": "2026-12-11T01:30:00Z",
  "device": {"mn": "888888800000000000000001", "dauId": "1868...", "siteId": "1868...", "siteName": "1 号排口", "orgId": "1"},
  "data": {
    "version": "2017",
    "dataTime": "2026-12-11T01:30:00Z",
    "refill": false,
    "values": {"w01018": {"Rtd": "25.6", "Flag": "N"}}
  }
}
```

- `id` 重发时不变，接收方按它去重（投递是「至少一次」）。64 位 ID 一律输出成字符串。
- 监测值保留报文里的原样字符串，不丢精度。
- 原始报文里的 PW、NewPW、NewSK 一律打码；密钥事件只给创建和到期时间。
- 各类型的 `data` 样例：`GET /api/v1/push/data-types`。

**模板**：字段映射（改名、嵌套、固定值、小数位）、时间格式（ISO UTC、带时区、`yyyy-MM-dd HH:mm:ss`、毫秒 / 秒时间戳）、时区、命名风格（camel / snake / pascal）。

## 4. Webhook 签名

配置了 `secret` 时，每个请求带：

- `X-EH-Timestamp`：Unix 秒
- `X-EH-Signature`：`sha256=` + HMAC-SHA256(secret, `时间戳 + "." + 请求体原文`) 的小写十六进制

接收方建议：校验时间戳在 ±5 分钟内；用收到的原始字节验签；用定长比较。单条模式还带 `X-EH-Message-Id`，批量模式请求体是 JSON 数组并带 `X-EH-Batch-Size`。

## 5. 可靠投递

- 每个目标一个内存队列；失败先就地重试 2 次，再落库按退避重试（1 秒起，翻倍，最长 10 分钟），到投递上限进死信。
- Webhook：2xx 成功；408、429、5xx、超时、连接失败重试；其他 4xx 直接进死信。
- 熔断：连续失败 5 次暂停 30 秒，之后每次加倍，最长 5 分钟；暂停期间消息转存库里。
- 死信可以单条或按时间段重投，默认保留 30 天（`eh.platform.retention.push-dead-days`）。
- **按时段补推**：选订阅和时间段，把历史的 `data.rtd`、`data.stat` 重新推一遍（最长 31 天、5 万条），报文里带 `data.replay: true`。

## 6. 接口

`/api/v1/push/**`，权限 `push:view`、`push:manage`：目标 `/targets`（含 `/test`、`/enable`、`/disable`、`/stats`、`/failures`）、订阅 `/subscriptions`（含 `/preview`）、补推 `/replay`、投递日志 `/outbox`、死信 `/dead-letters`。完整说明见 Swagger（`/swagger-ui.html`）。
