简体中文 | [English](README.en.md)

# env-hub 小物环境设备平台

开源的 HJ 212 环境监测设备平台：2005 / 2017 / 2025 三个版本混接，2025 版的 SM4 加密和联网激活都支持，开箱即用；数据可以转发给上级 HJ 212 平台，也可以推送到 Webhook / MQTT / Kafka 或通过开放接口给任何系统；内置 AI 辅助和 Agent（默认关闭）。

平台只管**设备接进来、数据看得到、命令下得去、数据转得出去**，不带监管业务流程。

> **状态：开发中。** 已完成：HJ 212 接入（2005 / 2017 / 2025 混接、SM4 加密、联网激活、命令下发与跟踪、同一 MN 多连接）、命令行数采仪模拟器、登录与权限、组织用户角色、审计日志、系统设置、通知渠道、平台监控、开放接口令牌、推送中心骨架和管理后台框架（中英双语）。台账、数据入库与查询、报警、转发与推送、AI 正在逐步实现，数采仪登记目前在内存里（配置或接口登记），未完成的页面在后台里显示为占位页。

## 模块

| 模块 | 内容 |
|---|---|
| env-hub-core | 事件与总线、模块之间的接口、通用返回、多语言、文件存储 |
| env-hub-access | HJ 212 接入：会话、版本识别、加解密与密钥、联网激活、命令跟踪、补采 |
| env-hub-platform | 台账、监测数据、报警与通知、组织权限、系统设置、平台监控 |
| env-hub-integration | HJ 212 转发、数据推送、开放接口 |
| env-hub-ai | 模型网关、AI 辅助、平台助手、运维值守、MCP |
| env-hub-server | 启动入口，一个 jar 按角色（access / platform / integration）启用 |
| env-hub-web | 管理后台前端（Vite + Vue 3 + TypeScript + Element Plus） |
| env-hub-simulator | 命令行数采仪模拟器，开发和联调用 |

## 构建

需要 JDK 21、Maven 3.9+、Node.js 22.12+。

```bash
# 前端
cd env-hub-web
npm install
npm run build
cd ..

# 后端（-Pweb 把前端打进 jar）
mvn -B clean verify -Pweb
```

产物是 `env-hub-server/target/env-hub.jar`。不打前端时去掉 `-Pweb`。

HJ 212 协议依赖 [iot-protocols](https://github.com/xiaowu-iot/iot-protocols) 的 protocol-hj212，固定使用正式发布的版本（见根 pom 的 `iot-protocols.version`，目前 0.2.0）。如果这个版本还没有发布到 Maven 中央仓库，先按 tag `v0.2.0` 在本地安装协议库。

## 运行

```bash
java -jar env-hub-server/target/env-hub.jar
```

- 管理后台：<http://localhost:8087>
- 管理员 `admin` 的初始密码在数据目录的 `data/initial-admin-password.txt` 里，登录后请修改密码，修改后这个文件自动删除。
- 数采仪接入端口 9212，附录 H 文件上传端口 9213。
- 默认使用数据目录下的 H2 数据库，也支持 MySQL 8。部署时复制 `config/application.yml.example` 为 jar 同目录下的 `config/application.yml`，只改需要改的项。
- 接口文档：<http://localhost:8087/swagger-ui.html>

## 快速体验

仓库自带命令行数采仪模拟器 env-hub-simulator，构建后在 `env-hub-simulator/target/env-hub-simulator.jar`，不需要别的工具。

1. 起平台，未登记的数采仪自动建档（正式部署建议用默认的待审核）：

   ```bash
   java -jar env-hub-server/target/env-hub.jar --eh.hj212.unknown-device=AUTO_CREATE
   ```

2. 另开一个终端起模拟器：3 台 2017 版废水数采仪，10 秒一条实时数据、1 分钟一条分钟数据：

   ```bash
   java -jar env-hub-simulator/target/env-hub-simulator.jar --port=9212 --count=3 --version=2017 --rtd-interval=10
   ```

   模拟器每 30 秒打印一次在线数、发出的报文和收到的 9014 / 9013 应答。其他参数见 `--help`：版本 `--version=2005|2017|2025`、介质 `--medium=water|gas`、加密 `--encrypt --key=...`、联网激活 `--activate`、场景 `--scenario=NORMAL|OVER_LIMIT|FAULT|OFFLINE`（断线场景重连后补传，2025 版带 RF=1）。

3. 2025 版加密 + 联网激活：模拟器以空 MN 上传 1001，平台进待激活列表；管理员赋码后下发 1002，数采仪按新 MN 上线并加密上传：

   ```bash
   java -jar env-hub-simulator/target/env-hub-simulator.jar --version=2025 --medium=gas --encrypt --key=1234567890abcdef --activate --rtd-interval=10

   # 登录拿令牌（密码在 data/initial-admin-password.txt）
   TOKEN=$(curl -s -H 'Content-Type: application/json' -d '{"username":"admin","password":"初始密码"}' \
     http://localhost:8087/api/v1/auth/login | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')
   # 先建一个站点，记下返回的站点 ID
   curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"orgId":1,"name":"2 号烟囱","siteType":"WASTEGAS"}' http://localhost:8087/api/v1/sites
   # 待激活列表，记下记录 id
   curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8087/api/v1/activations
   # 赋码并登记初始密钥；返回命令记录 ID，用 GET /api/v1/commands/{commandId} 看结果
   curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"siteId":"站点ID","mn":"010000A8900016F000169DC0","initialKey":"1234567890abcdef"}' \
     http://localhost:8087/api/v1/activations/记录ID/approve
   ```

4. 看在线连接、下发命令（以 1011 提取现场机时间为例）：

   ```bash
   curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8087/api/v1/access/sessions
   curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"mn":"888888800000000000000001","cn":"1011"}' http://localhost:8087/api/v1/access/commands
   ```

## 许可证

[Apache License 2.0](LICENSE)
