package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.i18n.Messages;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

import java.util.Arrays;
import java.util.Optional;

/**
 * 可订阅推送的数据类型，和总线事件（{@link EventType}）对应：分钟 / 小时 / 日数据在总线上是同一种事件，
 * 推送时按周期拆开订阅；报警的产生、更新、关闭合成一类。{@link #code()} 写进订阅配置和推送报文，不要改。
 */
@Getter
@Accessors(fluent = true)
@RequiredArgsConstructor
public enum PushDataType {

    ONLINE("online", "push.type.online"),
    OFFLINE("offline", "push.type.offline"),
    RTD("rtd", "push.type.rtd"),
    MINUTE("minute", "push.type.minute"),
    HOUR("hour", "push.type.hour"),
    DAY("day", "push.type.day"),
    OTHER("other", "push.type.other"),
    SITE_INFO("site-info", "push.type.siteInfo"),
    COMMAND("command", "push.type.command"),
    PENDING("device-pending", "push.type.pending"),
    ACTIVATION("activation", "push.type.activation"),
    KEY("key", "push.type.key"),
    RAW("raw", "push.type.raw"),
    ALARM("alarm", "push.type.alarm");

    private final String code;
    private final String labelKey;

    /** 当前语言的显示名。 */
    public String label() {
        return Messages.get(labelKey);
    }

    /** 总线事件归到哪种推送数据类型。 */
    public static PushDataType of(HubEvent event) {
        return switch (event) {
            case HubEvent.SessionOnline e -> ONLINE;
            case HubEvent.SessionOffline e -> OFFLINE;
            case HubEvent.RtdReported e -> RTD;
            case HubEvent.StatReported e -> switch (e.period()) {
                case MINUTE -> MINUTE;
                case HOUR -> HOUR;
                case DAY -> DAY;
            };
            case HubEvent.OtherDataReported e -> OTHER;
            case HubEvent.SiteInfoReported e -> SITE_INFO;
            case HubEvent.CommandUpdated e -> COMMAND;
            case HubEvent.UnknownDeviceSeen e -> PENDING;
            case HubEvent.ActivationRequested e -> ACTIVATION;
            case HubEvent.KeyEvent e -> KEY;
            case HubEvent.RawFrame e -> RAW;
            case HubEvent.AlarmRaised e -> ALARM;
            case HubEvent.AlarmUpdated e -> ALARM;
            case HubEvent.AlarmClosed e -> ALARM;
        };
    }

    public static Optional<PushDataType> ofCode(String code) {
        return Arrays.stream(values()).filter(t -> t.code.equals(code)).findFirst();
    }
}
