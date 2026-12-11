简体中文 | [English](en/development.md)

# 开发规范

## 1. 环境

| 项 | 要求 |
|---|---|
| JDK | 21（Temurin）。协议库 [iot-protocols](https://github.com/xiaowu-iot/iot-protocols) 编译目标是 8，平台用 21 的特性 |
| Maven | 3.9+ |
| Node.js | 22.12+，只有改前端（`env-hub-web`）时需要 |
| 框架 | Spring Boot 4.2（Spring Framework 7、Hibernate 7、Jackson 3、Spring Security 7） |

协议库只用正式发布的固定版本（根 pom 的 `iot-protocols.version`）。还没发布到 Maven 中央仓库时，先按对应标签安装：

```bash
git clone --branch v0.2.0 https://github.com/xiaowu-iot/iot-protocols.git
(cd iot-protocols && mvn -B -pl protocol-hj212 -am install -DskipTests)
```

```bash
mvn -B verify                          # 构建并跑后端测试
mvn -B verify -Pweb                    # 连前端一起打进 jar（先在 env-hub-web 里 npm run build）
java -jar env-hub-server/target/env-hub.jar
```

## 2. 模块

| 模块 | 包 | 内容 | 依赖 |
|---|---|---|---|
| `env-hub-core` | `core` | 事件、总线、模块之间的接口、通用返回、多语言、加密、文件存储 | — |
| `env-hub-access` | `access` | HJ 212 接入：会话、版本、加解密与密钥、激活、命令跟踪、补采下发、原始报文 | core、protocol-hj212 |
| `env-hub-platform` | `platform` | 台账、数据入库与查询、完整性与排放量、报警、通知、命令中心、报文工具、组织权限、审计、设置、平台监控、租约 | core、protocol-hj212 |
| `env-hub-integration` | `integration` | HJ 212 转发、数据推送、开放接口 | core、platform、protocol-hj212 |
| `env-hub-ai` | `ai` | 模型网关、AI 辅助、平台助手、运维值守、MCP Server | core、platform、protocol-hj212 |
| `env-hub-server` | — | 启动入口、默认配置、端到端测试 | 全部 |
| `env-hub-simulator` | `simulator` | 命令行数采仪模拟器 | protocol-hj212 |
| `env-hub-web` | — | 前端（Vue 3 + Vite + TypeScript），独立的 npm 工程 | — |

包名统一以 `io.github.xiaowuiot.env.<模块>` 开头。接入和平台之间只通过 core 里的接口和事件交互（`EventBus`、`DeviceDirectory`、`SessionRegistry`、`CommandGateway`、`KeyVault`），不直接引用对方的类。

## 3. 代码风格

- **Java 21**：值对象、DTO、事件用 `record`；封闭的类型层次用 `sealed` + `switch` 模式匹配；后台任务用虚拟线程，虚拟线程里不要用 `synchronized` 包住 IO，用 `ReentrantLock`。Netty IO 线程里不碰数据库（测试里有守卫）。
- **Lombok**：配置类、表单用 `@Data`；JPA 实体用 `@Getter @Setter`，不用 `@Data`；构造器注入 `@RequiredArgsConstructor` + `private final`；日志 `@Slf4j`，带上 MN 等关键字段。
- **分层**：`controller`（只做参数校验和转换）→ `service`（业务、事务）→ `repository`，按功能分包。
- **注释**中文、说人话；HJ 212 相关的写清楚依据的章节（如「6.4.4」「附录 G.3 b」）。

## 4. 多语言

- 返回给用户的信息（异常、校验提示、导出表头、通知内容）一律走多语言：后端用 `Messages` / `BizException.i18n`，资源文件在各模块 `src/main/resources/i18n/<模块>.properties`（英文，兜底）和 `<模块>_zh.properties`（中文），UTF-8。
- 带参数的文案按 MessageFormat 写，参数 `{0}`、`{1}`，单引号写成两个 `''`；不带参数的文案原样输出，单引号只写一个。
- `env-hub-server` 的 `I18nBundlesTest` 检查：中英文键一一对应、没有空值、中英文参数一致、单引号写法、每个错误码都有中英文文案、代码里写死的键都存在。
- 前端文案放 `env-hub-web/src/locales/<语言>/<模块>.ts`，提交前跑 `npm run i18n:check`。

## 5. 接口

- 后台接口 `/api/v1/<资源>`（复数名词），开放接口 `/open/v1/...`，WebSocket `/ws/...`，MCP `/mcp`。
- 返回统一用 `ApiResponse<T>`，分页用 `PageResult<T>`（页码从 1 开始）；64 位 ID 在 JSON 里一律是字符串。
- 出错抛 `BizException(错误码)`，由全局异常处理转成 `ApiResponse`。错误码段：4xx / 5xx 通用，10xxx 接入与命令，20xxx 平台，40xxx 互联，50xxx AI。
- 参数校验用 `jakarta.validation` + `@Valid`；权限用 `@PreAuthorize("hasAuthority('模块:动作')")`；写操作加 `@Audited` 记审计。
- 接口写 OpenAPI 注解，文档在 `/swagger-ui.html`。

## 6. 数据库

- Flyway 管理表结构，脚本放各模块 `src/main/resources/db/migration/`，版本号按模块分段：platform V100~V199，integration V200~V299，ai V300~V399。共用一张历史表，配置了 `spring.flyway.out-of-order: true`。已经发布的脚本不能再改，改表结构一律加新脚本。
- SQL 同时兼容 H2（MySQL 模式）和 MySQL 8：只用 `BIGINT`、`INT`、`SMALLINT`、`VARCHAR`、`TEXT`、`BOOLEAN`、`DOUBLE`、`DECIMAL`、`TIMESTAMP(3)`；不用存储过程、触发器、`ENUM`、`JSON` 类型（JSON 存 `TEXT`）。
- 表名前缀 `eh_`，主键雪花 `BIGINT`，时间一律 `Instant`、数据库存 UTC。
- 监测数据这类大表不用 JPA，用 `JdbcTemplate` 批量写，按月分表。
- `MySqlCompatibilityTest` 用 Testcontainers 在 MySQL 8 上跑全量迁移，本机没有 Docker 时自动跳过，CI 上会跑。

## 7. 权限点

| 模块 | 权限点 |
|---|---|
| 系统 | `org:view` `org:manage` `user:view` `user:manage` `role:manage` `setting:manage` `audit:view` `ops:view` `dashboard:view` |
| 台账 | `site:view` `site:manage` `dau:view` `dau:manage` `dau:activate` `dau:key` `instrument:view` `instrument:manage` `factor:view` `factor:manage` |
| 数据 | `monitor:view` `data:view` `data:export` `validity:view` `backfill:manage` |
| 命令与工具 | `command:view` `command:send` `raw:view` `raw:capture` `tool:use` |
| 报警与通知 | `alarm:view` `alarm:handle` `notify:view` `notify:manage` |
| 互联 | `forward:view` `forward:manage` `push:view` `push:manage` `openapi:view` `openapi:manage` |
| AI | `ai:use` `ai:manage` `mcp:manage` `patrol:view` `patrol:manage` |

内置角色「管理员」拥有全部权限，「监控员」只读（概览、监测数据、报警、台账）。

权限点之外还有数据范围：除超级管理员外，用户只能看本组织及下级的数据。全平台共用的配置（系统设置、角色、推送目标和订阅、转发上级平台和绑定、AI 模型、全组织的 MCP 密钥、全局报警规则）只有超级管理员能改，受组织范围限制的用户即使有对应的权限点（包括拿到内置「管理员」角色的下级组织管理员）也只能看，后端返回 403，前端隐藏或置灰写操作（`auth.canGlobal`）。

## 8. 配置

- 每个模块一个 `@ConfigurationProperties` 类（前缀 `eh.<模块>`），**默认值写在类里**，`application.yml` 只在需要改默认值时写；部署样例见 `config/application.yml.example`。
- 可选功能（AI、MQTT、Kafka、自动补采）默认关闭，没配置时不影响启动。

## 9. 测试

- JUnit 5 + AssertJ。协议相关的测试用协议库生成的真实报文，标准附录 C 的示例做回归。
- 业务规则（完整性判定、排放量、报警判断、转发跨版本转换、推送重试）都要有单元测试。
- 端到端测试在 `env-hub-server`，用仓库自带的模拟器起真实连接。
- 需要数据库的测试用 H2，不连外部服务。

## 10. 提交

- 提交信息用中文，说清楚改了什么。
- 不提交 `config/application.yml`、`data/`、`logs/`、密钥文件。
