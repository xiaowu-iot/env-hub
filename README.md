简体中文 | [English](README.en.md)

# env-hub 小物环境设备平台

开源的 HJ 212 环境监测设备平台：2005 / 2017 / 2025 三个版本混接，2025 版的 SM4 加密和联网激活都支持，开箱即用；数据可以转发给上级 HJ 212 平台，也可以推送到 Webhook / MQTT / Kafka 或通过开放接口给任何系统；内置 AI 辅助和 Agent（默认关闭）。

平台只管**设备接进来、数据看得到、命令下得去、数据转得出去**，不带监管业务流程。

> **状态：开发中。** 目前完成的是工程骨架：多模块结构、登录与权限、组织用户角色、审计日志、系统设置、通知渠道、平台监控、开放接口令牌、推送中心骨架和管理后台框架（中英双语）。HJ 212 接入、台账、监测数据、命令、报警、转发与推送、AI 正在逐步实现，未完成的页面在后台里显示为占位页。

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

HJ 212 协议依赖 [iot-protocols](https://github.com/xiaowu-iot/iot-protocols) 的 protocol-hj212，固定使用正式发布的版本（见根 pom 的 `iot-protocols.version`）。接入模块接上协议库后，如果这个版本还没有发布到 Maven 中央仓库，需要先按对应的 tag 在本地安装协议库。

## 运行

```bash
java -jar env-hub-server/target/env-hub.jar
```

- 管理后台：<http://localhost:8087>
- 管理员 `admin` 的初始密码在数据目录的 `data/initial-admin-password.txt` 里，登录后请修改密码，修改后这个文件自动删除。
- 数采仪接入端口 9212，附录 H 文件上传端口 9213。
- 默认使用数据目录下的 H2 数据库，也支持 MySQL 8。部署时复制 `config/application.yml.example` 为 jar 同目录下的 `config/application.yml`，只改需要改的项。
- 接口文档：<http://localhost:8087/swagger-ui.html>

## 许可证

[Apache License 2.0](LICENSE)
