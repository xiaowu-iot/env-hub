简体中文 | [English](en/simulator.md)

# 数采仪模拟器

仓库自带的命令行模拟器 env-hub-simulator，不用真实设备就能把平台跑起来：三个版本、加密、联网激活、超标、故障、断线补传都能模拟，也能应答平台下发的命令。构建后在 `env-hub-simulator/target/env-hub-simulator.jar`。

```bash
java -jar env-hub-simulator/target/env-hub-simulator.jar --help
```

## 1. 参数

参数写成 `--名字=值`，开关类不带值。参数不认识或不合法时打印帮助并退出。

| 参数 | 默认 | 说明 |
|---|---|---|
| `--host` | 127.0.0.1 | 平台地址 |
| `--port` | 9212 | 平台接入端口 |
| `--count` | 1 | 模拟几台 |
| `--version` | 2017 | 2005 / 2017 / 2025 |
| `--mn-prefix` | 8888888 | MN = 前缀 + 序号补零到 24 位（2005 版 14 位） |
| `--start-index` | 1 | 序号从几开始 |
| `--pw` | 123456 | 访问密码 |
| `--medium` | water | `water` 废水（w01018、w21003、w01001、w00000，ST=32）或 `gas` 废气（a34013、a21026、a21002、a19001、a00000，ST=31） |
| `--st` | 按介质 | 覆盖 ST |
| `--rtd-interval` | 30 | 实时数据间隔（秒） |
| `--minute-interval` | 60 | 分钟数据间隔（秒） |
| `--heartbeat` | 60 | 心跳 9015 间隔（秒，只有 2025 版发，0 不发） |
| `--encrypt` | 关 | SM4 加密（只能用于 2025） |
| `--key` | 自动生成 | 加密的初始密钥，16 个字符；不填时生成一个并打印出来 |
| `--activate` | 关 | 联网激活：以空 MN 上传 1001，等平台赋码（只能用于 2025） |
| `--scenario` | NORMAL | 场景，见下 |
| `--offline-after` | 120 | OFFLINE 场景：在线多少秒后断线 |
| `--offline-seconds` | 60 | OFFLINE 场景：断线多少秒 |

## 2. 场景

| 场景 | 行为 |
|---|---|
| NORMAL | 基准值加正弦变化和噪声，标记 N |
| OVER_LIMIT | 第一个有限值的因子每 5 条有 1 条超标（限值的 1.3~1.8 倍）：废水是 COD，废气是颗粒物 |
| FAULT | 每 10 条有 1 条所有因子标 M（维护）；第二个因子每 6 条有 1 条标 D（故障） |
| OFFLINE | 在线一段时间后断开，断线期间的数据缓存起来（最多 1 万条），重连后补传，2025 版补传带 RF=1 |

## 3. 发什么

- 2011 实时数据、2051 分钟数据（DataTime 是上一分钟的开始）。
- 跨过整点、零点时发 2061 小时数据、2031 日数据（启动时所在的上一小时、上一天不发）。
- 只有流量带累计值 Cou。
- 2025 版发 9015 心跳；`--activate` 时连上就发 1001（硬件序号 `6970000000001SIM` + 8 位序号），每 30 秒重发直到被赋码，赋码前不发数据。
- 2025 且 `--encrypt` 时按标准加密上行的数据类报文和 1014；9011、9012、9015、1001 是明文。
- 不发 2111、2041、3020 等其他报文。

## 4. 应答平台命令

| 平台下发 | 模拟器怎么回 |
|---|---|
| 1002 赋码 | 硬件序号对得上就换成新 MN，回 9011、9012，开始上传；对不上回 QnRtn=2 |
| 1011 提取时间 | 回当前时间 |
| 1061 / 1063 | 回实时 / 分钟数据间隔 |
| 1062 / 1064 设置间隔 | 校验取值后马上按新间隔上报，回 9012。实时数据间隔 2017 为 30~3600 秒、2025 为 1~3600 秒；分钟数据间隔只认标准列出的值；超出范围回 ExeRtn=3 |
| 1072 改访问密码 | 之后用新密码上报 |
| 1014 换钥 | 之后用新密钥加密，旧密钥保留用于解密 |
| 2051 / 2061 / 2031 提取历史数据 | 时间段内每个时段回一条（现场随机生成，不是真的历史数据），然后 9012。每条命令最多回 1500 条（平台补采一条命令最多要 120 条分钟、24 条小时、31 条日数据），超过的不回数据，9012 回 ExeRtn=3 |
| 其他命令 | 回 9011、9012 成功，不做实际动作 |

## 5. 输出

启动时打印设备数、版本、介质、场景、目标地址和前几个 MN（加密时打印密钥）；之后每 30 秒打印一行在线数、发出的报文数、收到的 9014 / 9013 应答数、平台请求数和补传数。

## 6. 例子

```bash
# 3 台 2017 废水，10 秒一条实时数据
java -jar env-hub-simulator.jar --count=3 --version=2017 --rtd-interval=10

# 2025 废气，加密 + 联网激活
java -jar env-hub-simulator.jar --version=2025 --medium=gas --encrypt --key=1234567890abcdef --activate

# 10 台超标场景，MN 从 101 号开始
java -jar env-hub-simulator.jar --count=10 --start-index=101 --scenario=OVER_LIMIT

# 断线补传：在线 60 秒、断 30 秒
java -jar env-hub-simulator.jar --version=2025 --scenario=OFFLINE --offline-after=60 --offline-seconds=30
```

平台默认把未登记的数采仪放进待审核列表；试用时可以用 `--eh.hj212.unknown-device=AUTO_CREATE` 启动平台，让模拟器连上就自动建档。

## 7. 在测试里用

env-hub-server 的端到端测试用它跑多台设备、多场景：`new Simulator(new SimulatorOptions()...).start()`，见 `Hj212EndToEndTest`、`DataBackfillEndToEndTest`、`AlarmEndToEndTest`、`CommandCenterEndToEndTest`、`ForwardEndToEndTest`。
