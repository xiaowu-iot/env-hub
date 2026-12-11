<div align="center">

# env-hub（小物环境设备平台）

**开源的 HJ 212 环境监测设备平台**

2005 / 2017 / 2025 混接 → 数据入库与完整性 → 命令与补采 → 报警 → 转发上级平台与推送 → AI 值守，一个平台走完

[English](README.en.md) · [快速开始](#快速开始) · [功能一览](#功能一览) · [文档](#文档) · [配套教程](https://learn.xiaowuiot.com)

[![许可证](https://img.shields.io/badge/%E8%AE%B8%E5%8F%AF%E8%AF%81-Apache--2.0-blue)](LICENSE)
[![JDK](https://img.shields.io/badge/JDK-21-orange)](#开发)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6db33f)](#开发)
[![HJ 212](https://img.shields.io/badge/HJ%20212-2005%20%2F%202017%20%2F%202025-0aa36b)](#亮点)
[![QQ](https://img.shields.io/badge/QQ-177183719-12B7F5?logo=tencentqq&logoColor=white)](#联系作者)

</div>

<p align="center"><img src="docs/images/dashboard.png" alt="首页概览" width="100%"></p>

## 亮点

- **三个版本混接**：HJ/T 212—2005、HJ 212—2017、HJ 212—2025 的数采仪接同一个端口，按报文识别版本；回话用对方的版本，命令按设备的版本组包，命令清单按版本过滤
- **2025 新机制全支持**：SM4 加密（长度和 CRC 按明文）、密钥登记与 1014 自动换钥、到期提醒、换钥过渡期新旧密钥都试；MN 为空的数采仪联网激活（1001 → 管理员核对赋码 → 1002）；心跳、补传标志 RF、新数据标记
- **转发上级平台**：一台数采仪转给一个或多个上级 HJ 212 平台，原样透传或重组（换 MN 和密码、2017 ↔ 2025 跨版本转换、用上级的密钥加密），断线积压补发带 RF=1，上级提取历史数据直接从本地库回
- **数据推送和开放接口**：Webhook（HMAC 签名）/ MQTT / Kafka 订阅推送，字段模板、失败重试、熔断、死信、按时段补推；REST 开放接口按令牌限定组织，只读或可下发命令
- **MCP 与 AI 助手**：查询和命令能力以 MCP 工具开放给外部 Agent；报文解读、接入诊断、数据异常研判、平台助手、运维值守；规则优先，不配模型也能用，写操作要人确认
- **算法按标准开源**：附录 G 有效数据判定、8.1.1 / 8.2.1 负值零值修正、附录 D 排放量全部内置，取舍口径写在文档里
- **开箱即用**：一个 jar，内置 H2 下载就能跑，生产切 MySQL 8；自带数采仪模拟器，不用真机也能跑通
- **中英文双语**：界面、接口返回信息、文档都提供中英文

## 界面预览

<table>
  <tr>
    <td width="50%"><img src="docs/images/realtime.png" alt="实时数据"><br><p align="center">实时数据：按站点看最新值、标记，超限标红</p></td>
    <td width="50%"><img src="docs/images/site-curve.png" alt="历史曲线"><br><p align="center">站点详情：实时 / 分钟 / 小时 / 日曲线、限值线、超限点</p></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/commands.png" alt="命令中心"><br><p align="center">命令中心：按设备版本列出可用命令，表单下发、全程跟踪</p></td>
    <td width="50%"><img src="docs/images/raw-monitor.png" alt="报文监视"><br><p align="center">报文监视：实时收发、加密报文显示明文、点一条逐段解析</p></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/forward.png" alt="HJ 212 转发"><br><p align="center">HJ 212 转发：上级平台链路、绑定、转发队列和补发</p></td>
    <td width="50%"><img src="docs/images/alarms.png" alt="报警"><br><p align="center">报警：超标、离线、标记异常、缺数等，确认和关闭</p></td>
  </tr>
</table>

## 架构

```mermaid
flowchart LR
    D["数采仪<br/>HJ 212 2005 / 2017 / 2025"] -- "TCP（2025 可 SM4 加密）" --> A
    subgraph S["env-hub（单进程）"]
        A["接入<br/>会话、版本、加解密、激活、命令跟踪、补采"]
        B(["事件总线"])
        P["平台<br/>台账、数据、完整性、报警、通知、权限、AI"]
        X["互联<br/>HJ 212 转发、推送"]
        A --> B --> P
        B --> X
        P -- "命令" --> A
    end
    P --> W["浏览器"]
    X --> U["上级 HJ 212 平台"]
    X --> O["Webhook / MQTT / Kafka"]
    P -.开放接口 / MCP.-> AG["行业系统、外部 Agent"]
```

数采仪的报文在接入层解出来后变成事件放进事件总线，入库、报警、转发、推送各自订阅，一个慢了不拖累接入。当前版本全部角色在一个进程里运行。详见 [架构说明](docs/architecture.md)。

## 快速开始

需要 JDK 21、Maven 3.9+、Node.js 22.12+。

```bash
# 1. 安装协议库（尚未发布到 Maven 中央仓库，按 env-hub 锁定的版本标签安装）
git clone --branch v0.2.0 https://github.com/xiaowu-iot/iot-protocols.git
(cd iot-protocols && mvn -B -pl protocol-hj212 -am install -DskipTests)

# 2. 构建平台（含前端）
git clone https://github.com/xiaowu-iot/env-hub.git && cd env-hub
(cd env-hub-web && npm ci && npm run build)
mvn -B verify -Pweb

# 3. 启动（试用时让未登记的数采仪自动建档）
java -jar env-hub-server/target/env-hub.jar --eh.hj212.unknown-device=AUTO_CREATE
```

- 浏览器打开 <http://localhost:8087>，管理员 `admin` 的初始密码在 `data/initial-admin-password.txt` 里，改密码后这个文件自动删除。
- 把数采仪的上位机地址设为本机 IP、端口 `9212`。未登记的数采仪默认进「数采仪台账 → 未登记」列表等管理员登记，正式环境保持默认即可。
- 默认使用内置 H2，数据在 `./data`。生产环境改用 MySQL 8，参考 [config/application.yml.example](config/application.yml.example) 和 [部署](docs/deployment.md)。
- 接口文档：<http://localhost:8087/swagger-ui.html>。

### 用模拟器试一下

手边没有数采仪时，另开一个终端起仓库自带的模拟器：

```bash
# 3 台 2017 废水数采仪，10 秒一条实时数据
java -jar env-hub-simulator/target/env-hub-simulator.jar --count=3 --version=2017 --rtd-interval=10

# 2025 废气数采仪，SM4 加密 + 联网激活（在「台账 → 数采仪台账 → 待激活」里赋码）
java -jar env-hub-simulator/target/env-hub-simulator.jar --version=2025 --medium=gas --encrypt --key=1234567890abcdef --activate
```

模拟器还能模拟超标、故障、断线补传，并应答平台下发的命令，见 [模拟器](docs/simulator.md)。

### Docker

```bash
docker compose -f docker/compose.yaml up -d      # 单节点 + MySQL 8（先按上面第 2 步构建好 jar）
```

## 功能一览

- **设备接入**：HJ 212 三个版本混接；粘包半包、长度按 UTF-8 字节、CRC；分包按 MN + CN + PNUM + DataTime 归组；同一 MN 多条连接；未登记数采仪自动建档、待审核或拒绝；2025 SM4 加密、密钥管理、联网激活、心跳、补传；现场机请求校时（1013）时平台自动下发当前时间（1012）
- **台账**：组织、站点（废水、废气、空气、地表水、噪声、扬尘……）、数采仪、自动监测设备（3019 设备唯一标识）、附录 B 因子字典和自定义因子、站点因子的单位、小数位、限值
- **数据**：实时、分钟、小时、日、运行状态、运行时间、原始数据、噪声、标样核查、炉膛温度、现场机信息（3020）全部入库，字段全保留；DataTime 按标准语义；数据标记按版本解释；实时看板、站点地图、历史曲线、多站点查询和导出
- **数据完整性与排放量**：附录 G 小时有效判定、负值零值修正、日有效 75%、传输率和有效率；附录 D 小时 / 日排放量；站点 × 小时日历，缺数一键补采，可开自动补采
- **命令**：表 12 全部下行命令做成表单，9011 → 数据 → 9012 全程跟踪，QnRtn / ExeRtn 中文解释，超时重发；赋码、换钥、改访问密码走专门流程并同步台账
- **报文工具**：报文监视、临时抓包、逐段解析、组包、长度和 CRC 计算、SM4 加解密
- **报警**：超标（上下限、连续 N 次）、离线、数据标记异常、恒值、突变、缺数、密钥将到期、转发中断；停运、维护、补传的数据不参与超标判断；钉钉、企业微信、飞书、邮件、Webhook 通知；处置到确认和关闭
- **互联**：HJ 212 转发（原样透传 / 重组、跨版本、重新加密、断线补发、上级提取）、数据推送（Webhook / MQTT / Kafka）、开放接口
- **AI 与 Agent**：报文解读、接入诊断、数据异常研判、平台助手、运维值守、MCP Server；模型自行配置（OpenAI 兼容接口或 Claude），默认关闭
- **系统**：用户、角色、权限点、组织与数据范围、登录日志、操作审计、通知渠道、系统设置、平台监控（连接数、报文速率、积压、链路状态）、暗色主题

平台不包含监管业务（预警派单、处置审核、考核通报等）。业务系统通过 HJ 212 转发、数据推送、开放接口或 MCP 接入。

## 端口

| 端口 | 用途 |
|---|---|
| 8087 | Web：后台、接口、WebSocket、开放接口、MCP |
| 9212 | HJ 212 数采仪接入 |

## 配置要点

部署配置放在 jar 同目录的 `config/application.yml`，从 [config/application.yml.example](config/application.yml.example) 复制，常改的有：

| 配置 | 默认 | 说明 |
|---|---|---|
| `eh.hj212.port` | 9212 | 数采仪接入端口 |
| `eh.hj212.unknown-device` | PENDING | 未登记数采仪：AUTO_CREATE / PENDING / REJECT |
| `eh.hj212.key.*` | 90 天有效、提前 7 天提醒 | 2025 密钥有效期、换钥过渡期 |
| `eh.data.*-retention-days` | 实时 90 天、分钟 400 天 | 监测数据保留期，小时和日数据不清理 |
| `eh.platform.retention.*` | 见部署文档第 8 节 | 日志、命令记录、报警、AI 对话等流水的保留期 |
| `eh.validity.*` | — | 缺数判定时间、废气有效分钟数、富氧燃烧站点、废水修正规则 |
| `eh.backfill.auto.enabled` | false | 自动补采 |
| `eh.integration.outbound.*` | 禁止回环和链路本地 | 推送、转发的出站地址检查 |
| `eh.integration.push.kafka-allowed-servers` | 空（不允许 Kafka 目标） | 允许推送的 Kafka 集群 |
| `eh.ai.enabled` | false | AI 与 MCP 总开关 |
| `spring.datasource.*` | H2 | 换 MySQL 8 |

## 文档

| 文档 | 说明 |
|---|---|
| [架构说明](docs/architecture.md) | 模块、事件、报文处理流程、数据存储 |
| [部署](docs/deployment.md) | 单节点、MySQL、Docker、反向代理、密钥文件、安全默认值、保留期与上限 |
| [HJ 212 转发](docs/hj212-forward.md) | 原样透传与重组、跨版本标记映射、补发与 RF=1、上级提取 |
| [数据推送](docs/push.md) | 订阅、报文格式、模板、Webhook 签名、可靠投递 |
| [开放接口](docs/open-api.md) | 令牌、接口清单、错误码 |
| [MCP](docs/mcp.md) | 接入方式、访问密钥、工具清单、写操作确认 |
| [AI 与 Agent](docs/ai.md) | 模型接入、规则优先、发给模型的内容、写操作确认 |
| [数据有效性与排放量](docs/validity-emission.md) | 附录 G、8.1.1、附录 D 的实现口径 |
| [模拟器](docs/simulator.md) | 参数、场景、应答的命令 |
| [开发规范](docs/development.md) | 环境、构建、编码、多语言、数据库、测试约定 |
| [前端](env-hub-web/README.md) | 前端工程、多语言约定 |

## 开发

```bash
mvn -B verify                                   # 构建并运行后端测试
cd env-hub-web
npm run dev                                     # 前端开发服务器（代理到 8087）
npm run type-check && npm run lint && npm run i18n:check
```

## 目录结构

```
env-hub-core/          共享内核：事件、事件总线、模块之间的接口、多语言、加密、文件存储
env-hub-access/        HJ 212 接入：会话、版本、加解密与密钥、联网激活、命令跟踪、补采下发
env-hub-platform/      平台：台账、数据、完整性与排放量、报警、通知、命令中心、报文工具、权限、审计、平台监控
env-hub-integration/   互联：HJ 212 转发、数据推送、开放接口
env-hub-ai/            AI 与 Agent：模型网关、AI 辅助、平台助手、运维值守、MCP Server
env-hub-server/        启动入口：一个 jar 装配全部模块
env-hub-simulator/     命令行数采仪模拟器
env-hub-web/           前端：Vite + Vue 3 + TypeScript + Element Plus
docker/                Dockerfile 与 compose
config/                配置样例
docs/                  文档
```

技术栈：JDK 21（虚拟线程、record、sealed + 模式匹配）、Spring Boot 4.2、Netty、H2 / MySQL 8 + Flyway、Vue 3。协议编解码在 [iot-protocols](https://github.com/xiaowu-iot/iot-protocols)。

## 后续规划

- 分角色、多节点部署：跨进程的事件总线和命令网关，接入、平台、互联分开扩容
- 附录 H 多媒体文件、VOCs 谱图的 HTTP 上传接收

## 支持项目

如果 env-hub 对你有帮助，欢迎点个 ⭐ Star，或者推荐给身边做环境监测平台的朋友，这是对项目最大的支持。

遇到问题、有好的想法，欢迎提 Issue，每条都会看。

如果你愿意，也可以请作者喝杯咖啡，所有支持都会用在项目的持续维护上。谢谢！

<p>
  <img src="docs/images/sponsor-card-wechat.png" alt="微信支付" width="240">
  &emsp;&emsp;&emsp;&emsp;&emsp;
  <img src="docs/images/sponsor-card-alipay.png" alt="支付宝" width="240">
</p>

付款时请核对收款方为「小物学长」，收款码以本仓库（GitHub xiaowu-iot/env-hub）为准，其他地方的复制品与本项目无关。

名单按付款记录显示的昵称列出（已打码）；想换成别的昵称或附上 GitHub 主页，可以提个 Issue、加 QQ 177183719，或在公众号私信告诉我。

### 致谢

| 昵称 | 时间 |
|---|---|
| 🦊\*u | 2026-12 |

[查看全部致谢名单](https://github.com/xiaowu-iot/.github/blob/main/SPONSORS.md)

## 许可证

[Apache-2.0](LICENSE)，见 [NOTICE](NOTICE)。

## 联系作者

作者：小物学长

- **QQ**：177183719
- **邮箱**：177183719@qq.com
- 使用问题、功能建议欢迎提 [Issue](https://github.com/xiaowu-iot/env-hub/issues)；平台开发的系统讲解见[配套教程](https://learn.xiaowuiot.com)
