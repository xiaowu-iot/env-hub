简体中文 | [English](en/deployment.md)

# 部署

## 1. 部署形态

当前版本官方支持的是**单节点**：接入（access）、平台（platform）、互联（integration）和 AI 在同一个进程里，事件总线在进程内。默认配置就是这样，`eh.roles` 保持为空即可。

- 分角色部署（接入、平台、互联拆到不同进程）和多节点部署是后续规划，要等跨进程的事件总线和命令网关实现之后，见第 11 节。
- 平台里有一套基于数据库的租约（`eh.platform.lease`）：报警判断、完整性补算、自动补采、过期数据清理、定时巡检只在持有租约的节点上跑。它只是一道保险，防止误开了多个平台节点时定时任务重复执行，**不代表支持多节点**。
- Docker Compose 提供的也是单节点 + MySQL。

## 2. 运行

```bash
java -jar env-hub.jar
```

- 数据目录默认是工作目录下的 `data/`（`eh.data-dir`），里面有 H2 数据库、密钥文件、导出文件；日志在 `logs/`。
- 部署配置放在工作目录的 `config/application.yml`，从 [config/application.yml.example](../config/application.yml.example) 复制，只改需要改的项。
- 管理员 `admin` 的初始密码写在 `data/initial-admin-password.txt`，第一次改密码后这个文件自动删除。也可以首次启动前用 `eh.platform.security.bootstrap-admin-password` 指定。
- 端口：Web 8087（浏览器、接口、WebSocket、开放接口、MCP）、数采仪接入 9212。防火墙放行这两个。
- 健康检查：`GET /actuator/health`。

用 systemd、WinSW 之类把 `java -jar env-hub.jar` 注册成服务，工作目录设成 jar 所在目录（`data/`、`config/`、`logs/` 都相对它）。JVM 参数按机器内存设置，比如 `-Xmx2g`。

## 3. 数据库

### MySQL 8（生产推荐）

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

- 表结构由 Flyway 在启动时自动建好、升级，不用手工执行脚本。
- **时间列一律按 UTC 存**，连接串里的 `connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true` 不要去掉。页面显示、按天统计用 `eh.zone`（默认 Asia/Shanghai）。
- 实时数据、分钟数据按月分表（`eh_rtd_yyyyMM` 等），过期的整月表直接删除。
- 从 H2 换到 MySQL 不会自动迁移数据，建议一开始就定好。

### H2（试用）

默认用数据目录下的 H2 文件库，下载即可运行，适合试用和小规模。注意默认连接串带 `AUTO_SERVER=TRUE`，H2 会额外打开一个 TCP 端口供其他进程连同一个库。生产环境请用 MySQL；坚持用 H2 时把连接串里的 `AUTO_SERVER=TRUE` 去掉：

```yaml
spring:
  datasource:
    url: jdbc:h2:file:./data/db/env-hub;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE
```

## 4. Docker

```bash
# 先构建 jar（含前端）
(cd env-hub-web && npm ci && npm run build)
mvn -B verify -Pweb

# 单节点 + MySQL 8
docker compose -f docker/compose.yaml up -d
```

- 镜像只装构建好的 jar（JRE 21，非 root 用户运行），数据卷 `/app/data`、日志卷 `/app/logs`，端口 8087、9212。
- 数据库密码用环境变量 `EH_DB_PASSWORD`、`EH_DB_ROOT_PASSWORD` 或同目录的 `.env` 文件改。
- 部署配置放 `docker/config/application.yml`（参考同目录的 `application.yml.example`），挂载到容器的 `/app/config`。
- 初始密码：`docker compose -f docker/compose.yaml exec env-hub cat /app/data/initial-admin-password.txt`。
- 容器时区不影响数据：数据库存 UTC，业务时区看 `eh.zone`。

## 5. 反向代理

Web 端口建议放在 Nginx 之类的反向代理后面，由它做 HTTPS。

- **转发头**：在代理后面时必须配置

  ```yaml
  server:
    forward-headers-strategy: framework   # 或 native
  ```

  并让代理带上 `X-Forwarded-For`、`X-Forwarded-Proto`。不配的话平台看到的来源 IP 全是代理的地址：按 IP 的登录失败限制会把所有人当成一个 IP，登录日志、审计里的 IP 也不对。开放接口令牌的 IP 白名单同理。
- **WebSocket**：`/ws` 需要代理支持协议升级（Nginx 里设 `proxy_http_version 1.1` 和 `Upgrade`、`Connection` 头）。AI 助手的对话用 SSE，代理要关掉对 `/api/v1/ai/chat` 的响应缓冲（`proxy_buffering off`）。
- **CSP**：建议在代理上给页面加内容安全策略（Content-Security-Policy），作为防 XSS 的又一道防线。登录令牌存在浏览器本地存储里，CSP 能挡住注入脚本把它读走。一个起点：

  ```
  default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline';
  img-src 'self' data: blob: https://webrd01.is.autonavi.com https://webrd02.is.autonavi.com https://webrd03.is.autonavi.com https://webrd04.is.autonavi.com;
  connect-src 'self'; frame-ancestors 'self'; object-src 'none'; base-uri 'self'
  ```

  `img-src` 按实际用的地图瓦片服务（高德、天地图、OpenStreetMap）改。页面首屏有一段设置暗色主题的内联脚本，被 `script-src 'self'` 拦下只会让暗色主题首屏闪一下白，不影响功能。

## 6. 密钥文件

库里的秘密字段都加密存放，界面和接口只显示指纹或 `******`。用到的密钥文件都在 `data/keys/` 下，首次启动自动生成，权限只给当前用户：

| 文件 | 加密什么 | 配置 |
|---|---|---|
| `master.key`（主密钥） | 数采仪的密钥和访问密码、模型 key | `eh.hj212.key.master-key-file` 可以指到别处 |
| `integration.key` | 上级平台的密码和密钥、推送目标的密码和签名密钥 | 固定在 `{eh.data-dir}/keys/` |
| `jwt.key` | 登录令牌签名 | `eh.platform.security.jwt-secret` 可以直接给值 |

- **`data/keys/` 和数据库分开备份。** 只拿到数据库解不出这些秘密；反过来，丢了密钥文件，库里对应的加密字段都解不开，只能重新录入。
- 通知渠道（钉钉、企业微信、飞书、Webhook）的地址和加签密钥目前按原文存库，接口返回时打码；数据库本身要按敏感数据保管。
- 启动日志会打印主密钥指纹（SHA-256 前 8 位），平台监控页也能看到。

## 7. 安全相关的默认值

| 项 | 默认 | 说明 |
|---|---|---|
| 未登记数采仪 | `PENDING` 进待审核列表 | 试用时可以改成 `AUTO_CREATE`，正式环境不建议 |
| 推送、转发的出站地址 | 禁止本机回环、链路本地（含云主机元数据地址），允许内网 | 部署在公有云时建议 `eh.integration.outbound.allow-private: false`，再用 `allow-cidrs` 精确放行 |
| 通知 Webhook 的地址 | 禁止本机和内网 | 内网接收端用 `eh.platform.notify.outbound.allowed-hosts` 放行 |
| 模型接口地址 | 禁止本机和内网 | 本机或内网的模型（如 Ollama）用 `eh.ai.outbound.allowed-hosts` 放行 |
| AI 与 MCP | 关闭 | `eh.ai.enabled: true` 后才可用 |
| 跨域 | 只放行开发用的 `http://localhost:5173` | 前后端分开部署时配 `eh.platform.web.cors-allowed-origins` |
| 登录失败 | 同一账号连续 5 次锁 15 分钟，同一 IP 50 次 | `eh.platform.security.*`；在代理后面要先配好转发头（第 5 节） |

## 8. 保留期与上限

会持续增长的数据都有保留期，过期的由平台的定时任务清理：

| 数据 | 默认 | 配置 |
|---|---|---|
| 实时数据 | 90 天（整月分表删除） | `eh.data.rtd-retention-days` |
| 分钟数据 | 400 天（整月分表删除） | `eh.data.minute-retention-days` |
| 其他数据、现场机信息 | 400 天 | `eh.data.other-retention-days` |
| 小时、日数据 | 不清理 | — |
| 临时抓包的报文 | 抓包结束后 24 小时 | `eh.hj212.raw-capture-retention` |
| 审计日志、登录日志 | 180 天 | `eh.platform.retention.*` |
| 通知记录 | 90 天 | `eh.platform.notify.record-retention-days` |
| 转发队列：已发送 / 死信 | 3 天 / 30 天 | `eh.integration.forward.sent-retention` / `dead-retention` |
| 推送分钟统计 | 7 天 | `eh.integration.push.stats-retention-days` |
| AI 调用日志、工具日志 | 30 天 | `eh.ai.log-retention-days` |
| 巡检报告 | 90 天 | `eh.ai.patrol.retention-days` |

<!-- 修复子任务新增的保留期和上限配置项合入后补充到这里 -->

## 9. 出站放行清单

| 去哪 | 端口 | 什么时候需要 |
|---|---|---|
| 上级 HJ 212 平台 | 上级给的端口 | 配了 HJ 212 转发 |
| Webhook / MQTT / Kafka | 目标的端口 | 配了数据推送 |
| 钉钉、企业微信、飞书、SMTP | 443 / 465 等 | 配了通知渠道 |
| 模型接口 | 443 | 开了 AI |
| 地图瓦片服务 | 443 | 浏览器直接访问，服务器不用 |

## 10. 备份与升级

- 备份：数据库（H2 时是 `data/db/`，停服务后复制；MySQL 用 mysqldump）+ `data/keys/`（分开存放）+ `config/application.yml`。
- 升级：停服务 → 备份 → 换 jar → 启动，Flyway 自动升级表结构。1.0 之前接口和配置可能调整，升级前看版本说明。

## 11. 后续规划

- **分角色、多节点部署**：跨进程的事件总线和命令网关（接口已在 core 里预留），接入节点、平台节点、互联节点分开扩容。
- **附录 H 多媒体文件、VOCs 谱图上传**：接收现场机通过 HTTP 上传的文件，和 2013 原始数据关联。
