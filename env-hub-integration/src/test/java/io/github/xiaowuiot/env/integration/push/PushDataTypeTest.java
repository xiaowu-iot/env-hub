package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.model.AlarmInfo;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PushDataTypeTest {

    private static final DeviceRef DEVICE = DeviceRef.unregistered("88888880000001");
    private static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");

    @Test
    void statEventsSplitByPeriod() {
        assertThat(PushDataType.of(stat(HubEvent.Period.MINUTE))).isEqualTo(PushDataType.MINUTE);
        assertThat(PushDataType.of(stat(HubEvent.Period.HOUR))).isEqualTo(PushDataType.HOUR);
        assertThat(PushDataType.of(stat(HubEvent.Period.DAY))).isEqualTo(PushDataType.DAY);
    }

    @Test
    void alarmEventsShareOneType() {
        AlarmInfo alarm = new AlarmInfo(1, DEVICE, "OFFLINE", "离线", 2, null, null, null, NOW, null, null);
        assertThat(PushDataType.of(new HubEvent.AlarmRaised(alarm, NOW))).isEqualTo(PushDataType.ALARM);
        assertThat(PushDataType.of(new HubEvent.AlarmClosed(alarm, NOW))).isEqualTo(PushDataType.ALARM);
        assertThat(PushDataType.of(new HubEvent.RtdReported(DEVICE, "2017", NOW, false, Map.of(), NOW)))
                .isEqualTo(PushDataType.RTD);
    }

    @Test
    void codesAreUniqueAndResolvable() {
        assertThat(Arrays.stream(PushDataType.values()).map(PushDataType::code).distinct().count())
                .isEqualTo(PushDataType.values().length);
        for (PushDataType t : PushDataType.values()) {
            assertThat(PushDataType.ofCode(t.code())).contains(t);
        }
    }

    private static HubEvent stat(HubEvent.Period period) {
        return new HubEvent.StatReported(DEVICE, "2017", "2061", period, NOW, false, false, null,
                Map.of("w01018", Map.of("Avg", "25.6", "Flag", "N")), NOW);
    }
}
