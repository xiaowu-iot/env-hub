package io.github.xiaowuiot.env.simulator;

import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;

import java.util.Locale;

/**
 * 模拟器参数。命令行用 {@code --名称=值}，测试里直接用 setter 组装。
 */
public final class SimulatorOptions {

    /** 监测介质：决定上报哪些因子和系统编码 ST。 */
    public enum Medium {
        /** 废水排口：COD、氨氮、pH、流量，ST=32 */
        WATER,
        /** 废气排口：颗粒物、SO2、NOx、O2、流量，ST=31 */
        GAS
    }

    /** 场景。 */
    public enum Scenario {
        /** 数值在正常范围，标记 N */
        NORMAL,
        /** 主要因子（COD / SO2）隔几条超过限值 */
        OVER_LIMIT,
        /** 隔几条带故障 D、维护 M 标记 */
        FAULT,
        /** 定时断线，期间的数据缓存，重连后补传（2025 版带 RF=1） */
        OFFLINE
    }

    private String host = "127.0.0.1";
    private int port = 9212;
    private int count = 1;
    private int version = 2017;
    private String mnPrefix = "8888888";
    private int startIndex = 1;
    private String password = "123456";
    private Medium medium = Medium.WATER;
    private String st;
    private int rtdIntervalSeconds = 30;
    private int minuteIntervalSeconds = 60;
    private int heartbeatSeconds = 60;
    private boolean encrypt;
    private String key;
    private boolean activate;
    private Scenario scenario = Scenario.NORMAL;
    private int offlineAfterSeconds = 120;
    private int offlineSeconds = 60;
    private int reconnectSeconds = 5;

    public static String usage() {
        return """
                env-hub-simulator: HJ 212 data acquisition unit simulator

                Usage: java -jar env-hub-simulator.jar [--name=value ...]

                  --host=127.0.0.1          platform address
                  --port=9212               platform HJ 212 port
                  --count=1                 number of devices
                  --version=2017            protocol version: 2005 / 2017 / 2025
                  --mn-prefix=8888888       MN prefix; the device index fills the rest (24 chars, 14 for 2005)
                  --start-index=1           index of the first device
                  --pw=123456               access password PW
                  --medium=water            water (COD, NH3-N, pH, flow) / gas (PM, SO2, NOx, O2, flow)
                  --st=                     system code, default 32 for water and 31 for gas
                  --rtd-interval=30         seconds between real-time data (2011)
                  --minute-interval=60      seconds between minute data (2051); hourly / daily data follow the clock
                  --heartbeat=60            seconds between heartbeats (9015, 2025 only)
                  --encrypt                 encrypt data with SM4 (2025 only)
                  --key=                    16-character key; generated and printed when omitted
                  --activate                start with an empty MN and go through 1001 / 1002 activation (2025 only)
                  --scenario=NORMAL         NORMAL / OVER_LIMIT / FAULT / OFFLINE
                  --offline-after=120       OFFLINE: seconds online before each disconnect
                  --offline-seconds=60      OFFLINE: seconds offline; data is cached and resent (RF=1 on 2025)
                  --help                    show this help
                """;
    }

    /** 解析命令行参数，不认识的参数抛 {@link IllegalArgumentException}。 */
    public static SimulatorOptions parse(String[] args) {
        SimulatorOptions o = new SimulatorOptions();
        for (String arg : args) {
            if (!arg.startsWith("--")) {
                throw new IllegalArgumentException("Unknown argument: " + arg);
            }
            int eq = arg.indexOf('=');
            String name = eq < 0 ? arg.substring(2) : arg.substring(2, eq);
            String value = eq < 0 ? "true" : arg.substring(eq + 1).trim();
            switch (name) {
                case "host" -> o.host = value;
                case "port" -> o.port = Integer.parseInt(value);
                case "count" -> o.count = Integer.parseInt(value);
                case "version" -> o.version(Integer.parseInt(value));
                case "mn-prefix" -> o.mnPrefix = value;
                case "start-index" -> o.startIndex = Integer.parseInt(value);
                case "pw" -> o.password = value;
                case "medium" -> o.medium = Medium.valueOf(value.toUpperCase(Locale.ROOT));
                case "st" -> o.st = value.isEmpty() ? null : value;
                case "rtd-interval" -> o.rtdIntervalSeconds = Integer.parseInt(value);
                case "minute-interval" -> o.minuteIntervalSeconds = Integer.parseInt(value);
                case "heartbeat" -> o.heartbeatSeconds = Integer.parseInt(value);
                case "encrypt" -> o.encrypt = Boolean.parseBoolean(value);
                case "key" -> o.key = value.isEmpty() ? null : value;
                case "activate" -> o.activate = Boolean.parseBoolean(value);
                case "scenario" -> o.scenario = Scenario.valueOf(value.toUpperCase(Locale.ROOT));
                case "offline-after" -> o.offlineAfterSeconds = Integer.parseInt(value);
                case "offline-seconds" -> o.offlineSeconds = Integer.parseInt(value);
                default -> throw new IllegalArgumentException("Unknown argument: --" + name);
            }
        }
        o.validate();
        return o;
    }

    public void validate() {
        if (version != 2005 && version != 2017 && version != 2025) {
            throw new IllegalArgumentException("--version must be 2005, 2017 or 2025");
        }
        if ((encrypt || activate) && version != 2025) {
            throw new IllegalArgumentException("--encrypt and --activate need --version=2025");
        }
        if (key != null && key.length() != Hj212Crypto.KEY_LENGTH) {
            throw new IllegalArgumentException("--key must be 16 characters");
        }
        if (count < 1 || rtdIntervalSeconds < 1 || minuteIntervalSeconds < 1) {
            throw new IllegalArgumentException("--count and intervals must be positive");
        }
        int length = mnLength();
        if (!activate && mnPrefix.length() >= length) {
            throw new IllegalArgumentException("--mn-prefix must be shorter than " + length + " characters");
        }
    }

    /** MN 长度：2017 / 2025 版 24 位，2005 版 14 位。 */
    int mnLength() {
        return version == 2005 ? 14 : 24;
    }

    /** 第 i 台（从 0 开始）的 MN：前缀 + 序号补零到规定长度。 */
    public String mnOf(int i) {
        String n = Integer.toString(startIndex + i);
        int pad = mnLength() - mnPrefix.length() - n.length();
        return mnPrefix + "0".repeat(Math.max(0, pad)) + n;
    }

    /** Flag 里的版本号：2005 为 0，2017 为 1，2025 为 2。 */
    int versionCode() {
        return switch (version) {
            case 2005 -> 0;
            case 2025 -> 2;
            default -> 1;
        };
    }

    String stOrDefault() {
        return st != null ? st : medium == Medium.GAS ? "31" : "32";
    }

    public String host() {
        return host;
    }

    public SimulatorOptions host(String host) {
        this.host = host;
        return this;
    }

    public int port() {
        return port;
    }

    public SimulatorOptions port(int port) {
        this.port = port;
        return this;
    }

    public int count() {
        return count;
    }

    public SimulatorOptions count(int count) {
        this.count = count;
        return this;
    }

    public int version() {
        return version;
    }

    public SimulatorOptions version(int version) {
        this.version = version;
        return this;
    }

    public String mnPrefix() {
        return mnPrefix;
    }

    public SimulatorOptions mnPrefix(String mnPrefix) {
        this.mnPrefix = mnPrefix;
        return this;
    }

    public SimulatorOptions startIndex(int startIndex) {
        this.startIndex = startIndex;
        return this;
    }

    public String password() {
        return password;
    }

    public SimulatorOptions password(String password) {
        this.password = password;
        return this;
    }

    public Medium medium() {
        return medium;
    }

    public SimulatorOptions medium(Medium medium) {
        this.medium = medium;
        return this;
    }

    public SimulatorOptions st(String st) {
        this.st = st;
        return this;
    }

    public int rtdIntervalSeconds() {
        return rtdIntervalSeconds;
    }

    public SimulatorOptions rtdIntervalSeconds(int seconds) {
        this.rtdIntervalSeconds = seconds;
        return this;
    }

    public int minuteIntervalSeconds() {
        return minuteIntervalSeconds;
    }

    public SimulatorOptions minuteIntervalSeconds(int seconds) {
        this.minuteIntervalSeconds = seconds;
        return this;
    }

    public int heartbeatSeconds() {
        return heartbeatSeconds;
    }

    public SimulatorOptions heartbeatSeconds(int seconds) {
        this.heartbeatSeconds = seconds;
        return this;
    }

    public boolean encrypt() {
        return encrypt;
    }

    public SimulatorOptions encrypt(boolean encrypt) {
        this.encrypt = encrypt;
        return this;
    }

    public String key() {
        return key;
    }

    public SimulatorOptions key(String key) {
        this.key = key;
        return this;
    }

    public boolean activate() {
        return activate;
    }

    public SimulatorOptions activate(boolean activate) {
        this.activate = activate;
        return this;
    }

    public Scenario scenario() {
        return scenario;
    }

    public SimulatorOptions scenario(Scenario scenario) {
        this.scenario = scenario;
        return this;
    }

    public int offlineAfterSeconds() {
        return offlineAfterSeconds;
    }

    public SimulatorOptions offlineAfterSeconds(int seconds) {
        this.offlineAfterSeconds = seconds;
        return this;
    }

    public int offlineSeconds() {
        return offlineSeconds;
    }

    public SimulatorOptions offlineSeconds(int seconds) {
        this.offlineSeconds = seconds;
        return this;
    }

    public int reconnectSeconds() {
        return reconnectSeconds;
    }

    public SimulatorOptions reconnectSeconds(int seconds) {
        this.reconnectSeconds = seconds;
        return this;
    }
}
