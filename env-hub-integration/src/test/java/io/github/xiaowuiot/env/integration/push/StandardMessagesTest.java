package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.model.AlarmInfo;
import io.github.xiaowuiot.env.integration.support.SiteScope;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 标准推送报文：字段、因子过滤、不带密码密钥；站点范围；模板。
 */
class StandardMessagesTest {

    static final DeviceRef DEVICE = new DeviceRef("88888880000001", 1001L, 2001L, "1# 排口", 3001L);
    static final Instant NOW = Instant.parse("2026-12-11T08:30:05.123Z");

    @Test
    void statMessageFields() {
        HubEvent e = new HubEvent.StatReported(DEVICE, "2017", "2061", HubEvent.Period.HOUR,
                Instant.parse("2026-12-11T07:00:00Z"), true, true, 9_000_000_001L,
                Map.of("w01018", Map.of("Avg", "25.60", "Flag", "N")), NOW);
        Map<String, Object> m = StandardMessages.withId(StandardMessages.render(e), 42);
        assertThat(m.keySet()).containsExactly("id", "type", "occurredAt", "device", "data");
        assertThat(m.get("id")).isEqualTo("42");
        assertThat(m.get("type")).isEqualTo("data.stat");
        assertThat(m.get("occurredAt")).isEqualTo("2026-12-11T08:30:05.123Z");
        assertThat(m.get("device")).isEqualTo(Map.of("mn", "88888880000001", "dauId", "1001", "siteId", "2001",
                "siteName", "1# 排口", "orgId", "3001"));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) m.get("data");
        assertThat(data).containsEntry("period", "HOUR").containsEntry("dataTime", "2026-12-11T07:00:00Z")
                .containsEntry("refill", true).containsEntry("fetched", true).containsEntry("commandId", "9000000001")
                .containsEntry("cn", "2061").containsEntry("version", "2017");
        // 原样字符串，不丢精度
        assertThat(data.get("values")).isEqualTo(Map.of("w01018", Map.of("Avg", "25.60", "Flag", "N")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void onlyFactorsKeepsSelectedAndParams() {
        HubEvent e = new HubEvent.OtherDataReported(DEVICE, "2025", "2081", NOW, false,
                Map.of("", Map.of("RestartTime", "20261211080000"), "w01018", Map.of("Rtd", "1")), NOW);
        Map<String, Object> standard = StandardMessages.render(e);
        Map<String, Object> only = StandardMessages.onlyFactors(standard, Set.of("w01018"));
        assertThat(((Map<String, Object>) ((Map<String, Object>) only.get("data")).get("values")).keySet())
                .containsExactlyInAnyOrder("", "w01018");
        // 一个选中的因子都没有：不推
        assertThat(StandardMessages.onlyFactors(standard, Set.of("w21003"))).isNull();
        // 没有监测值的事件不受因子过滤影响
        Map<String, Object> offline = StandardMessages.render(new HubEvent.SessionOffline(DEVICE, "c1", "超时", NOW));
        assertThat(StandardMessages.onlyFactors(offline, Set.of("w21003"))).isSameAs(offline);
        // 原报文不被改
        assertThat(((Map<String, Object>) ((Map<String, Object>) standard.get("data")).get("values"))).hasSize(2);
    }

    @Test
    void noSecretsInMessages() {
        HubEvent raw = new HubEvent.RawFrame(DEVICE, "c1", HubEvent.Direction.DOWN,
                "##0100QN=1;ST=91;CN=1072;PW=123456;MN=88888880000001;Flag=5;CP=&&NewPW=654321&&ABCD\r\n",
                true, false, NOW);
        String frame = (String) StandardMessages.data(raw).get("frame");
        assertThat(frame).doesNotContain("123456").doesNotContain("654321").contains("PW=******")
                .contains("NewPW=******");
        HubEvent key = new HubEvent.RawFrame(DEVICE, "c1", HubEvent.Direction.DOWN,
                "QN=1;CN=1014;PW=abc;CP=&&SKCreateTime=20261211;NewSK=abcdefghijklmnop&&", true, false, NOW);
        assertThat((String) StandardMessages.data(key).get("frame")).doesNotContain("abcdefghijklmnop")
                .doesNotContain("PW=abc");
        // 密钥事件只有时间
        HubEvent k = new HubEvent.KeyEvent(DEVICE, HubEvent.KeyAction.ROTATED, "20261211080000000",
                NOW.plusSeconds(3600), NOW);
        assertThat(StandardMessages.data(k)).containsOnlyKeys("action", "skCreateTime", "expiresAt");
    }

    @Test
    void everyEventTypeHasSample() {
        for (EventType t : EventType.values()) {
            HubEvent e = SampleEvents.of(t, NOW);
            assertThat(e.type()).isEqualTo(t);
            assertThat(StandardMessages.render(e)).containsEntry("type", t.code());
        }
        AlarmInfo a = ((HubEvent.AlarmRaised) SampleEvents.of(EventType.ALARM_RAISED, NOW)).alarm();
        assertThat(StandardMessages.alarm(a)).containsEntry("alarmId", "4000001").containsEntry("factorCode", "w01018");
    }

    @Test
    void siteScopeMatching() {
        DeviceRef unregistered = DeviceRef.unregistered("X1");
        assertThat(SiteScope.all(false).matches(DEVICE, Objects::equals)).isTrue();
        assertThat(SiteScope.all(false).matches(unregistered, Objects::equals)).isFalse();
        assertThat(SiteScope.all(true).matches(unregistered, Objects::equals)).isTrue();
        assertThat(SiteScope.of("SITE", "2001,2002", false).matches(DEVICE, Objects::equals)).isTrue();
        assertThat(SiteScope.of("SITE", "2002", false).matches(DEVICE, Objects::equals)).isFalse();
        // 组织含下级：上级组织 1 包含 3001
        assertThat(SiteScope.of("ORG", "1", false).matches(DEVICE, (a, b) -> a == 1L || a.equals(b))).isTrue();
        assertThat(SiteScope.of("ORG", "1", false).matches(DEVICE, Objects::equals)).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void templateKeepsFactorCodesAndRoundsValues() {
        HubEvent e = new HubEvent.RtdReported(DEVICE, "2017", NOW, false,
                Map.of("w01018", Map.of("Rtd", "25.678", "Flag", "N")), NOW);
        Map<String, Object> standard = StandardMessages.withId(StandardMessages.render(e), 7);
        // 命名风格只改标准字段名，因子编码和报文字段名（Rtd）原样
        Map<String, Object> snake = new PushTemplate(null, new PushTemplate.Format(null, PushTemplate.TimeFormat.EPOCH_SECONDS,
                null, PushTemplate.Naming.SNAKE)).compile().apply(standard);
        assertThat((Map<String, Object>) snake.get("device")).containsKeys("site_id", "site_name");
        Map<String, Object> data = (Map<String, Object>) snake.get("data");
        assertThat(data.get("data_time")).isEqualTo(NOW.getEpochSecond());
        assertThat((Map<String, Object>) data.get("values")).containsKey("w01018");
        assertThat((Map<String, Object>) ((Map<String, Object>) data.get("values")).get("w01018")).containsKey("Rtd");
        // 字段映射：监测值（字符串）按小数位取整
        Map<String, Object> mapped = new PushTemplate(List.of(new PushTemplate.FieldMapping("device.mn", "mn"),
                new PushTemplate.FieldMapping("data.values.w01018.Rtd", "cod", null, 1),
                new PushTemplate.FieldMapping(null, "platform", "eh", null))).compile().apply(standard);
        assertThat(mapped).containsExactly(Map.entry("id", "7"), Map.entry("mn", "88888880000001"),
                Map.entry("cod", 25.7), Map.entry("platform", "eh"));
    }
}
