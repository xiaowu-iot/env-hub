package io.github.xiaowuiot.env.core.event;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.model.AlarmInfo;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 总线上流动的全部事件。封闭层次：下游用 {@code switch} 模式匹配处理，新增事件时编译器会指出所有要补的地方。
 * <ul>
 *   <li>{@link DeviceEvent}：接入层从数采仪收到的数据和会话变化</li>
 *   <li>{@link PlatformEvent}：平台判断产生的事件（报警等）</li>
 * </ul>
 * 事件是不可变的，可以在多个订阅者之间共享，不要往里放可变对象。
 * <p>
 * 监测数据统一用「因子 → 字段 → 值」表示，如 {@code {"w01018": {"Rtd": "25.6", "Flag": "N"}}}；
 * 值保留报文里的原样字符串，不转成浮点数，避免丢精度。
 */
public sealed interface HubEvent {

    EventType type();

    Instant occurredAt();

    DeviceRef device();

    /** 统计数据的周期。 */
    enum Period {
        /** 分钟数据 2051 */
        MINUTE,
        /** 小时数据 2061 */
        HOUR,
        /** 日数据 2031 */
        DAY
    }

    /** 密钥事件的类别。 */
    enum KeyAction {
        /** 现场机发 1014 请求换钥 */
        REQUESTED,
        /** 换钥成功（收到 9012） */
        ROTATED,
        /** 即将到期 */
        EXPIRING,
        /** 收到的密文用登记的密钥都解不开（密钥不同步，比如平台重置了密钥、现场机还在用旧的） */
        DECRYPT_FAILED
    }

    /** 原始报文的方向。 */
    enum Direction {
        /** 数采仪 → 平台 */
        UP,
        /** 平台 → 数采仪 */
        DOWN
    }

    // ======================= 数采仪事件 =======================

    sealed interface DeviceEvent extends HubEvent {
    }

    record SessionOnline(DeviceRef device, DeviceSession session, Instant occurredAt) implements DeviceEvent {
        public EventType type() {
            return EventType.SESSION_ONLINE;
        }
    }

    /**
     * @param connectionId 断开的是哪条连接（同一 MN 可能还有别的连接在线）
     * @param reason       断开原因：超时、数采仪断开、平台主动断开……
     */
    record SessionOffline(DeviceRef device, String connectionId, String reason, Instant occurredAt)
            implements DeviceEvent {
        public EventType type() {
            return EventType.SESSION_OFFLINE;
        }
    }

    /**
     * 实时数据 2011。
     *
     * @param version  协议版本：2005 / 2017 / 2025
     * @param dataTime 采集时刻
     * @param refill   补传（2025 Flag 的 RF 位），不触发实时报警
     * @param values   因子 → 字段 → 值
     */
    record RtdReported(DeviceRef device, String version, Instant dataTime, boolean refill,
                       Map<String, Map<String, String>> values, Instant occurredAt) implements DeviceEvent {
        public RtdReported {
            values = copy(values);
        }

        public EventType type() {
            return EventType.DATA_RTD;
        }
    }

    /**
     * 分钟 / 小时 / 日数据。
     *
     * @param dataTime  时段开始时间（按原文语义）
     * @param fetched   是不是平台下发提取命令（补采）返回的数据
     * @param commandId 补采时关联的命令记录，主动上传为空
     */
    record StatReported(DeviceRef device, String version, String cn, Period period, Instant dataTime,
                        boolean refill, boolean fetched, Long commandId, Map<String, Map<String, String>> values,
                        Instant occurredAt) implements DeviceEvent {
        public StatReported {
            Objects.requireNonNull(period, "period");
            values = copy(values);
        }

        public EventType type() {
            return EventType.DATA_STAT;
        }
    }

    /**
     * 2013 / 2021 / 2041 / 2052 / 2062 / 2081 / 2111 和工况、用电实时数据，按 CN 区分。
     * 报文里不属于因子的参数（如 2081 的 RestartTime）放在空编码下：{@code {"": {"RestartTime": "..."}}}。
     */
    record OtherDataReported(DeviceRef device, String version, String cn, Instant dataTime, boolean refill,
                             Map<String, Map<String, String>> values, Instant occurredAt) implements DeviceEvent {
        public OtherDataReported {
            values = copy(values);
        }

        public EventType type() {
            return EventType.DATA_OTHER;
        }
    }

    /**
     * 现场机信息 3020（日志 / 状态 / 参数）和设备唯一标识 3019。
     *
     * @param values 3020：监测因子（PolId，没有时为空编码）→ InfoId → 值；3019：因子 → SN → 设备唯一标识；
     *               日志 {@code //...//} 原样保留
     */
    record SiteInfoReported(DeviceRef device, String version, String cn, Instant dataTime,
                            Map<String, Map<String, String>> values, Instant occurredAt) implements DeviceEvent {
        public SiteInfoReported {
            values = copy(values);
        }

        public EventType type() {
            return EventType.SITE_INFO;
        }
    }

    /**
     * 命令记录状态变化。
     *
     * @param status SENT / ACCEPTED / REJECTED / RECEIVING / SUCCESS / FAILED / TIMEOUT
     */
    record CommandUpdated(DeviceRef device, long commandId, String cn, String qn, String status, Instant occurredAt)
            implements DeviceEvent {
        public EventType type() {
            return EventType.COMMAND_UPDATE;
        }
    }

    /**
     * 未登记的数采仪发来数据。
     *
     * @param remoteAddress 远端地址
     * @param policy        当时的未登记策略：PENDING 进待审核列表 / REJECT 拒绝
     */
    record UnknownDeviceSeen(DeviceRef device, String remoteAddress, String policy, Instant occurredAt)
            implements DeviceEvent {
        public EventType type() {
            return EventType.DEVICE_PENDING;
        }
    }

    /**
     * 2025 联网激活请求 1001：MN 为空的数采仪上传硬件序号。
     *
     * @param hardware 硬件信息（CPUID、MAC 等，按原文字段名）
     */
    record ActivationRequested(DeviceRef device, String remoteAddress, Map<String, String> hardware,
                               Instant occurredAt) implements DeviceEvent {
        public ActivationRequested {
            hardware = hardware == null ? Map.of() : Map.copyOf(hardware);
        }

        public EventType type() {
            return EventType.ACTIVATION_REQUEST;
        }
    }

    /**
     * 密钥事件。只带密钥创建时间和到期时间，不带密钥本身。
     *
     * @param skCreateTime 密钥创建时间（报文里的 SKCreateTime 原样）
     */
    record KeyEvent(DeviceRef device, KeyAction action, String skCreateTime, Instant expiresAt, Instant occurredAt)
            implements DeviceEvent {
        public EventType type() {
            return EventType.KEY_EVENT;
        }
    }

    /**
     * 原始报文：完整一帧，含包头（##、长度）和 CRC，不含包尾 {@code \r\n}（明文帧、解密后重新组的帧、平台发出的帧写法都一样）。
     * 只有存在订阅者时接入层才会发布（报文监视、抓包、原样转发），
     * 用 {@link EventBus#hasSubscribers(EventType)} 判断，避免无谓的拷贝。
     *
     * @param crcOk     CRC 是否正确
     * @param decrypted     这一帧是不是解密后的明文（原帧是 SM4 密文）
     * @param authenticated 来自已通过密码校验、MN 一致的连接；false 时 device 是未登记的（只有报文里写的 MN），
     *                      不能当成这台数采仪发的
     */
    record RawFrame(DeviceRef device, String connectionId, Direction direction, String frame, boolean crcOk,
                    boolean decrypted, Instant occurredAt, boolean authenticated) implements DeviceEvent {
        public RawFrame {
            Objects.requireNonNull(frame, "frame");
        }

        public RawFrame(DeviceRef device, String connectionId, Direction direction, String frame, boolean crcOk,
                        boolean decrypted, Instant occurredAt) {
            this(device, connectionId, direction, frame, crcOk, decrypted, occurredAt, true);
        }

        public EventType type() {
            return EventType.RAW_FRAME;
        }
    }

    // ======================= 平台事件 =======================

    sealed interface PlatformEvent extends HubEvent {
        AlarmInfo alarm();

        default DeviceRef device() {
            return alarm().device();
        }
    }

    record AlarmRaised(AlarmInfo alarm, Instant occurredAt) implements PlatformEvent {
        public EventType type() {
            return EventType.ALARM_RAISED;
        }
    }

    /** 报警持续中有变化（次数累加、确认）。 */
    record AlarmUpdated(AlarmInfo alarm, Instant occurredAt) implements PlatformEvent {
        public EventType type() {
            return EventType.ALARM_UPDATED;
        }
    }

    record AlarmClosed(AlarmInfo alarm, Instant occurredAt) implements PlatformEvent {
        public EventType type() {
            return EventType.ALARM_CLOSED;
        }
    }

    /** 两层不可变拷贝，保留因子顺序。 */
    private static Map<String, Map<String, String>> copy(Map<String, Map<String, String>> values) {
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        values.forEach((k, v) -> out.put(k, v == null ? Map.of() : java.util.Collections.unmodifiableMap(
                new LinkedHashMap<>(v))));
        return java.util.Collections.unmodifiableMap(out);
    }
}
