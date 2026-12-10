package io.github.xiaowuiot.env.core.event;

import io.github.xiaowuiot.env.core.i18n.Messages;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

/**
 * 事件类型：总线订阅、推送订阅、WebSocket 订阅都按它过滤。{@link #code()} 用于对外（推送报文、配置），不要改。
 */
@Getter
@Accessors(fluent = true)
@RequiredArgsConstructor
public enum EventType {

    /** 数采仪上线：MN、远端地址、版本、是否加密 */
    SESSION_ONLINE("session.online", "core.event.sessionOnline"),
    /** 数采仪下线 */
    SESSION_OFFLINE("session.offline", "core.event.sessionOffline"),
    /** 实时数据 2011 */
    DATA_RTD("data.rtd", "core.event.dataRtd"),
    /** 统计数据：分钟 2051、小时 2061、日 2031 */
    DATA_STAT("data.stat", "core.event.dataStat"),
    /** 其他数据：2013 / 2021 / 2041 / 2052 / 2062 / 2081 / 2111、工况 p / 用电 d 实时数据 */
    DATA_OTHER("data.other", "core.event.dataOther"),
    /** 现场机信息 3020、设备唯一标识 3019 */
    SITE_INFO("site.info", "core.event.siteInfo"),
    /** 命令记录状态变化 */
    COMMAND_UPDATE("command.update", "core.event.commandUpdate"),
    /** 未登记的数采仪发来数据（按未登记策略进待审核列表或被拒绝） */
    DEVICE_PENDING("device.pending", "core.event.devicePending"),
    /** 2025 联网激活请求 1001 */
    ACTIVATION_REQUEST("activation.request", "core.event.activationRequest"),
    /** 密钥：1014 请求、换钥成功、即将到期、解密失败（密钥不同步） */
    KEY_EVENT("key", "core.event.keyEvent"),
    /** 收发的原始报文（只在开了报文监视或抓包时发） */
    RAW_FRAME("raw", "core.event.rawFrame"),
    ALARM_RAISED("alarm.raised", "core.event.alarmRaised"),
    ALARM_UPDATED("alarm.updated", "core.event.alarmUpdated"),
    ALARM_CLOSED("alarm.closed", "core.event.alarmClosed");

    private final String code;
    private final String labelKey;

    /** 当前语言的显示名。 */
    public String label() {
        return Messages.get(labelKey);
    }

    public static EventType ofCode(String code) {
        for (EventType t : values()) {
            if (t.code.equals(code)) {
                return t;
            }
        }
        throw new IllegalArgumentException(Messages.get("core.event.unknownType", code));
    }
}
