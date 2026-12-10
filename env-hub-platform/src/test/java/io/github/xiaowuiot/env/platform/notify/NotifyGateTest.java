package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.model.AlarmInfo;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 通知闸门（免打扰、限频）、模板渲染、渠道配置打码。
 */
class NotifyGateTest {

    @Test
    void quietHours() {
        LocalTime start = LocalTime.of(22, 0);
        LocalTime end = LocalTime.of(7, 0);
        assertThat(NotifyGate.quiet(start, end, LocalTime.of(23, 30))).isTrue();
        assertThat(NotifyGate.quiet(start, end, LocalTime.of(6, 59))).isTrue();
        assertThat(NotifyGate.quiet(start, end, LocalTime.of(7, 0))).isFalse();
        assertThat(NotifyGate.quiet(start, end, LocalTime.of(12, 0))).isFalse();
        assertThat(NotifyGate.quiet(LocalTime.of(12, 0), LocalTime.of(14, 0), LocalTime.of(13, 0))).isTrue();
        assertThat(NotifyGate.quiet(null, end, LocalTime.of(3, 0))).isFalse();
    }

    @Test
    void throttlePerKey() {
        NotifyGate gate = new NotifyGate();
        Instant t = Instant.parse("2026-12-01T00:00:00Z");
        Duration window = Duration.ofMinutes(10);
        assertThat(gate.tryAcquire("p|mn1|OVER_LIMIT", window, t)).isTrue();
        assertThat(gate.tryAcquire("p|mn1|OVER_LIMIT", window, t.plusSeconds(60))).isFalse();
        assertThat(gate.tryAcquire("p|mn2|OVER_LIMIT", window, t.plusSeconds(60))).isTrue();
        assertThat(gate.tryAcquire("p|mn1|OFFLINE", window, t.plusSeconds(60))).isTrue();
        assertThat(gate.tryAcquire("p|mn1|OVER_LIMIT", window, t.plusSeconds(600))).isTrue();
        assertThat(gate.tryAcquire("p|mn1|OVER_LIMIT", Duration.ZERO, t.plusSeconds(601))).isTrue();
    }

    @Test
    void templateRendersAlarmFields() {
        DeviceRef d = new DeviceRef("88888880000001", 1L, 2L, "1 号排口", 1L);
        AlarmInfo a = new AlarmInfo(1, d, "OVER_LIMIT", "超标", 3, "w01018", "125.6", "100",
                Instant.parse("2026-12-01T02:00:00Z"), null, "连续 3 次超过上限");
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        assertThat(MessageTemplate.render(MessageTemplate.defaultTitle(), a, false, zone)).isEqualTo("【严重】1 号排口 超标");
        String content = MessageTemplate.render(MessageTemplate.defaultContent(), a, false, zone);
        assertThat(content).contains("2026-12-01 10:00:00").contains("125.6").contains("w01018")
                .contains("88888880000001").contains("连续 3 次超过上限");
        assertThat(MessageTemplate.render("{siteName}{unknown}", a, true, zone)).isEqualTo("1 号排口{unknown}");
    }

    @Test
    void secretsMaskedAndKeptOnUpdate() {
        var original = new ChannelConfig.DingTalk("https://oapi.dingtalk.com/robot/send?access_token=abc", "SECxyz",
                List.of(), false);
        ChannelConfig masked = original.masked();
        assertThat(masked).isEqualTo(new ChannelConfig.DingTalk("https://oapi.dingtalk.com/robot/send?******",
                "******", List.of(), false));
        // 前端原样传回打码值：保留原来的地址令牌和密钥
        assertThat(masked.keepSecrets(original)).isEqualTo(original);
        var hook = new ChannelConfig.Webhook("https://example.com/hook", "s", Map.of("X-Key", "k"));
        assertThat(hook.masked().keepSecrets(hook)).isEqualTo(hook);
    }
}
