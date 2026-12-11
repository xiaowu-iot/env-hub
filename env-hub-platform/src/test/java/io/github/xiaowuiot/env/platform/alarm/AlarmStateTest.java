package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 报警状态以库为准：处置接口落到别的平台节点上关闭了报警（本节点引擎内存不知道），之后的触发不会并进已关闭的那条。
 * 这里直接改库模拟「别的节点关闭」。
 */
class AlarmStateTest extends IntegrationTestSupport {

    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AlarmEngine engine;

    private DeviceRef device(String admin, String s) throws Exception {
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "状态" + s,
                "siteType", "WASTEWATER"), 200));
        call(HttpMethod.PUT, "/api/v1/sites/" + site + "/factors", admin,
                List.of(Map.of("factorCode", "w01018", "upperLimit", 100)), 200);
        String mn = ("AS" + s + "000000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017"), 200));
        engine.invalidateLimits();
        return new DeviceRef(mn, dau, site, "状态" + s, 1L);
    }

    private void rtd(DeviceRef d, String value) {
        bus.publish(new HubEvent.RtdReported(d, "2017", Instant.now(), false,
                Map.of("w01018", Map.of("Rtd", value, "Flag", "N")), Instant.now()));
    }

    private List<Map<String, Object>> alarms(long rule, long dau) {
        return jdbc.queryForList("select * from eh_alarm where rule_id = ? and dau_id = ? order by first_at, id",
                rule, dau);
    }

    private long rule(String admin, long siteId) throws Exception {
        return createdId(call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "超标" + suffix(),
                "type", "OVER_LIMIT", "scope", "SITE", "scopeIds", List.of(siteId),
                "params", Map.of("consecutive", 1)), 200));
    }

    private void closeInDatabase(long id) {
        jdbc.update("update eh_alarm set status = 'CLOSED', close_by = 'other-node', close_at = ? where id = ?",
                java.time.LocalDateTime.now(), id);
    }

    @Test
    void closedOnAnotherNodeIsDroppedByTheTick() throws Exception {
        String admin = admin();
        DeviceRef d = device(admin, suffix());
        long rule = rule(admin, d.siteId());
        rtd(d, "150");
        await().atMost(Duration.ofSeconds(10)).until(() -> alarms(rule, d.dauId()).size() == 1);
        long first = ((Number) alarms(rule, d.dauId()).getFirst().get("id")).longValue();
        closeInDatabase(first);

        engine.tick();
        rtd(d, "160");
        await().atMost(Duration.ofSeconds(10)).until(() -> alarms(rule, d.dauId()).size() == 2);
        List<Map<String, Object>> list = alarms(rule, d.dauId());
        assertThat(list.getFirst().get("status")).isEqualTo("CLOSED");
        assertThat(((Number) list.getFirst().get("hits")).intValue()).isEqualTo(1);
        assertThat(list.getLast().get("status")).isEqualTo("OPEN");
        assertThat(list.getLast().get("alarm_value")).isEqualTo("160");
    }

    @Test
    void updateOfAClosedAlarmIsRefusedAndForgotten() throws Exception {
        String admin = admin();
        DeviceRef d = device(admin, suffix());
        long rule = rule(admin, d.siteId());
        rtd(d, "150");
        await().atMost(Duration.ofSeconds(10)).until(() -> alarms(rule, d.dauId()).size() == 1);
        long first = ((Number) alarms(rule, d.dauId()).getFirst().get("id")).longValue();
        closeInDatabase(first);

        // 恢复要写库：库里已关闭，不改那条，引擎把它从内存里拿掉
        rtd(d, "50");
        await().atMost(Duration.ofSeconds(10)).until(() -> engine.store().pending() == 0);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            rtd(d, "170");
            assertThat(alarms(rule, d.dauId())).hasSize(2);
        });
        Map<String, Object> old = alarms(rule, d.dauId()).getFirst();
        assertThat(old.get("recovered_at")).isNull();
        assertThat(old.get("close_by")).isEqualTo("other-node");
    }
}
