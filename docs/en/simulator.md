[简体中文](../simulator.md) | English

# DAU simulator

The repository ships a command-line simulator, env-hub-simulator, so you can run the platform without real hardware: all three versions, encryption, network activation, exceedances, faults and offline periods with refill, and replies to commands from the platform. After the build it is at `env-hub-simulator/target/env-hub-simulator.jar`.

```bash
java -jar env-hub-simulator/target/env-hub-simulator.jar --help
```

## 1. Options

Options are written `--name=value`; switches take no value. Unknown or invalid options print the help and exit.

| Option | Default | Description |
|---|---|---|
| `--host` | 127.0.0.1 | Platform address |
| `--port` | 9212 | Platform access port |
| `--count` | 1 | Number of units |
| `--version` | 2017 | 2005 / 2017 / 2025 |
| `--mn-prefix` | 8888888 | MN = prefix + index padded to 24 digits (14 on 2005) |
| `--start-index` | 1 | First index |
| `--pw` | 123456 | Access password |
| `--medium` | water | `water` wastewater (w01018, w21003, w01001, w00000, ST=32) or `gas` flue gas (a34013, a21026, a21002, a19001, a00000, ST=31) |
| `--st` | by medium | Override ST |
| `--rtd-interval` | 30 | Real-time data interval (seconds) |
| `--minute-interval` | 60 | Minute data interval (seconds) |
| `--heartbeat` | 60 | 9015 heartbeat interval (seconds, 2025 only, 0 to disable) |
| `--encrypt` | off | SM4 encryption (2025 only) |
| `--key` | generated | Initial key, 16 characters; generated and printed if omitted |
| `--activate` | off | Network activation: upload 1001 with an empty MN and wait for the platform to assign one (2025 only) |
| `--scenario` | NORMAL | Scenario, see below |
| `--offline-after` | 120 | OFFLINE scenario: seconds online before disconnecting |
| `--offline-seconds` | 60 | OFFLINE scenario: seconds offline |

## 2. Scenarios

| Scenario | Behaviour |
|---|---|
| NORMAL | Baseline plus a sine wave and noise, flag N |
| OVER_LIMIT | One in five values of the first factor with a limit exceeds it (1.3 to 1.8 × the limit): COD for wastewater, particulate matter for flue gas |
| FAULT | One in ten records flags every factor M (maintenance); one in six flags the second factor D (fault) |
| OFFLINE | Disconnects after a while, caches data while offline (up to 10,000 records) and sends it after reconnecting, with RF=1 on 2025 |

## 3. What it sends

- 2011 real-time data and 2051 minute data (DataTime is the start of the previous minute).
- 2061 hourly and 2031 daily data when crossing the full hour or midnight (not for the hour and day in which it started).
- Only flow carries the cumulative value Cou.
- On 2025, 9015 heartbeats; with `--activate`, 1001 on connect (hardware serial `6970000000001SIM` + an 8-digit index), repeated every 30 seconds until an MN is assigned, and no data before that.
- On 2025 with `--encrypt`, uplink data frames and 1014 are encrypted as the standard requires; 9011, 9012, 9015 and 1001 stay in plaintext.
- It does not send 2111, 2041, 3020 or other frames.

## 4. Replies to platform commands

| Platform sends | Simulator replies |
|---|---|
| 1002 assign MN | If the hardware serial matches, switches to the new MN, replies 9011 and 9012 and starts uploading; otherwise QnRtn=2 |
| 1011 read time | Current time |
| 1061 / 1063 | Real-time / minute interval |
| 1062 / 1064 set interval | Validates the value, switches to the new interval at once and replies 9012. The real-time interval may be 30–3600 seconds for 2017 and 1–3600 seconds for 2025; the minute interval accepts only the values listed in the standard; anything else gets ExeRtn=3 |
| 1072 change password | Uses the new password from then on |
| 1014 key change | Encrypts with the new key from then on, keeping the old one for decryption |
| 2051 / 2061 / 2031 history request | One record per period in the range (generated on the spot, not real history), then 9012. Up to 1,500 records per command (a platform backfill command needs at most 120 minute, 24 hourly or 31 daily records); beyond that no data is sent and 9012 returns ExeRtn=3 |
| Anything else | 9011 and 9012 success, no actual effect |

## 5. Output

On start it prints the number of units, version, medium, scenario, target address and the first few MNs (and the key when encrypting); then every 30 seconds one line with units online, frames sent, 9014 / 9013 replies received, platform requests and refilled records.

## 6. Examples

```bash
# Three 2017 wastewater units, real-time data every 10 seconds
java -jar env-hub-simulator.jar --count=3 --version=2017 --rtd-interval=10

# A 2025 flue gas unit with encryption and network activation
java -jar env-hub-simulator.jar --version=2025 --medium=gas --encrypt --key=1234567890abcdef --activate

# Ten units exceeding limits, MNs starting from index 101
java -jar env-hub-simulator.jar --count=10 --start-index=101 --scenario=OVER_LIMIT

# Offline with refill: 60 seconds online, 30 seconds offline
java -jar env-hub-simulator.jar --version=2025 --scenario=OFFLINE --offline-after=60 --offline-seconds=30
```

By default the platform holds unregistered units for review; for a trial, start the platform with `--eh.hj212.unknown-device=AUTO_CREATE` so simulated units are registered as soon as they connect.

## 7. In tests

The end-to-end tests in env-hub-server use it to run many units and scenarios: `new Simulator(new SimulatorOptions()...).start()`; see `Hj212EndToEndTest`, `DataBackfillEndToEndTest`, `AlarmEndToEndTest`, `CommandCenterEndToEndTest` and `ForwardEndToEndTest`.
