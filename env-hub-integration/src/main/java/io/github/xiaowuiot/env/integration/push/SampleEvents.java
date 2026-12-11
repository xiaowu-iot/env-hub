package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.model.AlarmInfo;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 每种事件一条样例，给订阅「预览」和接收方联调用。数据是虚构的。
 */
public final class SampleEvents {

    public static final DeviceRef DEVICE = new DeviceRef("88888880000001", 1_000_001L, 2_000_001L,
            "1# 废水排口", 3_000_001L);

    private SampleEvents() {
    }

    public static HubEvent of(EventType type, Instant now) {
        Instant hour = now.truncatedTo(ChronoUnit.HOURS).minus(1, ChronoUnit.HOURS);
        AlarmInfo alarm = new AlarmInfo(4_000_001L, DEVICE, "OVER_LIMIT", Messages.get("push.sample.alarmType"), 2,
                "w01018", "120.5", "100", now.minusSeconds(600), null, Messages.get("push.sample.alarmDetail"));
        return switch (type) {
            case SESSION_ONLINE -> new HubEvent.SessionOnline(DEVICE, new DeviceSession("c-0001", DEVICE.mn(),
                    "2017", false, "node-0", "10.0.0.8:52100", now, now), now);
            case SESSION_OFFLINE -> new HubEvent.SessionOffline(DEVICE, "c-0001",
                    Messages.get("push.sample.offlineReason"), now);
            case DATA_RTD -> new HubEvent.RtdReported(DEVICE, "2017", now.truncatedTo(ChronoUnit.SECONDS), false,
                    values("w01018", Map.of("Rtd", "25.6", "Flag", "N"), "w21003", Map.of("Rtd", "1.23", "Flag", "N")),
                    now);
            case DATA_STAT -> new HubEvent.StatReported(DEVICE, "2017", "2061", HubEvent.Period.HOUR, hour, false,
                    false, null, values("w01018", Map.of("Min", "20.1", "Avg", "25.6", "Max", "30.2", "Cou", "12.8",
                    "Flag", "N"), "w21003", Map.of("Min", "0.9", "Avg", "1.23", "Max", "1.5", "Cou", "0.62",
                    "Flag", "N")), now);
            case DATA_OTHER -> new HubEvent.OtherDataReported(DEVICE, "2017", "2081", now.truncatedTo(ChronoUnit.SECONDS),
                    false, values("", Map.of("RestartTime", "20261211080000")), now);
            case SITE_INFO -> new HubEvent.SiteInfoReported(DEVICE, "2017", "3020", now.truncatedTo(ChronoUnit.SECONDS),
                    values("w01018", Map.of("i12001", "1", "i13004", "168.0")), now);
            case COMMAND_UPDATE -> new HubEvent.CommandUpdated(DEVICE, 5_000_001L, "2061", "20261211083005123",
                    "SUCCESS", now);
            case DEVICE_PENDING -> new HubEvent.UnknownDeviceSeen(DeviceRef.unregistered("88888880009999"),
                    "10.0.0.9:52300", "PENDING", now);
            case ACTIVATION_REQUEST -> new HubEvent.ActivationRequested(DeviceRef.unregistered(""), "10.0.0.10:52400",
                    Map.of("i23005", "HWSN0001", "CPUID", "BFEBFBFF000906EA"), now);
            case KEY_EVENT -> new HubEvent.KeyEvent(DEVICE, HubEvent.KeyAction.EXPIRING, "20260912080000000",
                    now.plus(7, ChronoUnit.DAYS), now);
            case RAW_FRAME -> new HubEvent.RawFrame(DEVICE, "c-0001", HubEvent.Direction.UP,
                    "##0101QN=20261211083005123;ST=32;CN=2011;PW=123456;MN=88888880000001;Flag=5;"
                            + "CP=&&DataTime=20261211083000;w01018-Rtd=25.6,w01018-Flag=N&&1C80\r\n", true, false, now);
            case ALARM_RAISED -> new HubEvent.AlarmRaised(alarm, now);
            case ALARM_UPDATED -> new HubEvent.AlarmUpdated(alarm, now);
            case ALARM_CLOSED -> new HubEvent.AlarmClosed(new AlarmInfo(alarm.alarmId(), DEVICE, alarm.type(),
                    alarm.typeName(), alarm.level(), alarm.factorCode(), alarm.value(), alarm.limitValue(),
                    alarm.startedAt(), now, alarm.detail()), now);
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, String>> values(Object... kv) {
        Map<String, Map<String, String>> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put((String) kv[i], new LinkedHashMap<>((Map<String, String>) kv[i + 1]));
        }
        return m;
    }
}
