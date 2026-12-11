package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 报警接口：数据范围（列表、详情、处置、统计、首页）、批量确认、规则管理（类型定义、校验、内置规则、范围）。
 */
class AlarmApiTest extends IntegrationTestSupport {

    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AlarmEngine engine;

    record Unit(long org, long site, long dau, String mn, String name) {
    }

    private Unit unit(String admin) throws Exception {
        String s = suffix();
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "范" + s, "parentId", 1),
                200));
        String name = "范围站" + s;
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org, "name", name,
                "siteType", "WASTEGAS"), 200));
        call(HttpMethod.PUT, "/api/v1/sites/" + site + "/factors", admin,
                List.of(Map.of("factorCode", "a21026", "upperLimit", 10)), 200);
        String mn = ("SC" + s + "000000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017"), 200));
        // 在线，内置的离线规则不会给它报（别的测试会把时钟往前拨）
        jdbc.update("insert into eh_device_state (dau_id, online, last_seen, connection_count, encrypted, key_expiring, "
                + "updated_at) values (?, true, ?, 1, false, false, ?)", dau, java.time.LocalDateTime.now(),
                java.time.LocalDateTime.now());
        engine.invalidateLimits();
        return new Unit(org, site, dau, mn, name);
    }

    /** 内置的实时超标规则（限值 10，连续 1 次）产生一条报警，返回 ID。 */
    private long overLimit(Unit u) {
        bus.publish(new HubEvent.RtdReported(new DeviceRef(u.mn(), u.dau(), u.site(), u.name(), u.org()), "2017",
                Instant.now(), false, Map.of("a21026", Map.of("Rtd", "99", "Flag", "N")), Instant.now()));
        await().atMost(Duration.ofSeconds(10)).until(() -> !jdbc.queryForList(
                "select id from eh_alarm where rule_id = 120001 and dau_id = ?", Long.class, u.dau()).isEmpty());
        return jdbc.queryForObject("select id from eh_alarm where rule_id = 120001 and dau_id = ?", Long.class,
                u.dau());
    }

    private String user(String admin, long org, List<String> permissions) throws Exception {
        String s = suffix();
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "al" + s,
                "name", "报警" + s, "permissions", permissions), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "al" + s, "displayName", "al",
                "password", "Passw0rd1", "orgId", org, "roleIds", List.of(role)), 200);
        return login("al" + s, "Passw0rd1");
    }

    @Test
    void scopeOnListHandleStatsAndDashboard() throws Exception {
        String admin = admin();
        Unit mine = unit(admin);
        Unit other = unit(admin);
        long a = overLimit(mine);
        long b = overLimit(other);
        String user = user(admin, mine.org(), List.of("alarm:view", "alarm:handle", "dashboard:view"));

        JsonNode page = call(HttpMethod.GET, "/api/v1/alarms", user, null, 200).get("data");
        assertThat(page.get("total").asInt()).isEqualTo(1);
        assertThat(page.at("/items/0/id").asString()).isEqualTo(String.valueOf(a));
        assertThat(page.at("/items/0/siteName").asString()).isEqualTo(mine.name());
        call(HttpMethod.GET, "/api/v1/alarms/" + b, user, null, 403);
        call(HttpMethod.GET, "/api/v1/alarms?siteId=" + other.site(), user, null, 403);
        call(HttpMethod.POST, "/api/v1/alarms/" + b + "/ack", user, Map.of(), 403);
        call(HttpMethod.POST, "/api/v1/alarms/" + b + "/close", user, Map.of(), 403);

        // 首页：只数自己范围内的
        JsonNode overview = call(HttpMethod.GET, "/api/v1/dashboard/overview", user, null, 200).get("data");
        assertThat(overview.get("openAlarmCount").asInt()).isEqualTo(1);
        assertThat(overview.at("/alarmByLevel/2").asInt()).isEqualTo(1);
        assertThat(overview.at("/alarmByLevel/1").asInt()).isZero();
        assertThat(overview.get("recentAlarms")).hasSize(1);
        assertThat(overview.at("/recentAlarms/0/type").asString()).isEqualTo("OVER_LIMIT");

        // 统计
        JsonNode stats = call(HttpMethod.GET, "/api/v1/alarms/stats?begin=" + Instant.now().minusSeconds(3600)
                + "&end=" + Instant.now().plusSeconds(60), user, null, 200).get("data");
        assertThat(stats.get("total").asInt()).isEqualTo(1);
        assertThat(stats.get("open").asInt()).isEqualTo(1);
        assertThat(stats.at("/byType/0/type").asString()).isEqualTo("OVER_LIMIT");
        assertThat(stats.at("/byType/0/count").asInt()).isEqualTo(1);
        assertThat(stats.at("/byLevel/0/level").asInt()).isEqualTo(2);
        assertThat(stats.at("/bySite/0/siteName").asString()).isEqualTo(mine.name());

        // 批量确认：看不到的跳过
        JsonNode batch = call(HttpMethod.POST, "/api/v1/alarms/batch-ack", user,
                Map.of("ids", List.of(a, b, 1L), "remark", "批量"), 200).get("data");
        assertThat(batch.get("acked").asInt()).isEqualTo(1);
        assertThat(batch.get("skipped").asInt()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select status from eh_alarm where id = ?", String.class, a))
                .isEqualTo("ACKED");
        assertThat(jdbc.queryForObject("select status from eh_alarm where id = ?", String.class, b))
                .isEqualTo("OPEN");
        overview = call(HttpMethod.GET, "/api/v1/dashboard/overview", user, null, 200).get("data");
        assertThat(overview.get("openAlarmCount").asInt()).isZero();
        assertThat(call(HttpMethod.GET, "/api/v1/alarms?status=ACKED", user, null, 200).at("/data/total").asInt())
                .isEqualTo(1);

        // 没有 alarm:view：报警接口 403，首页不给报警字段
        String viewer = user(admin, mine.org(), List.of("dashboard:view"));
        call(HttpMethod.GET, "/api/v1/alarms", viewer, null, 403);
        JsonNode plain = call(HttpMethod.GET, "/api/v1/dashboard/overview", viewer, null, 200).get("data");
        assertThat(plain.get("openAlarmCount").isNull()).isTrue();
        assertThat(plain.get("recentAlarms").isNull()).isTrue();
        // 只能看不能处置
        String reader = user(admin, mine.org(), List.of("alarm:view"));
        call(HttpMethod.POST, "/api/v1/alarms/" + a + "/close", reader, Map.of(), 403);
        call(HttpMethod.GET, "/api/v1/alarms/" + a, null, null, 401);
    }

    @Test
    void ruleManagement() throws Exception {
        String admin = admin();
        JsonNode types = call(HttpMethod.GET, "/api/v1/alarm-rules/types", admin, null, 200).get("data");
        assertThat(types).hasSize(8);
        assertThat(types.at("/0/type").asString()).isEqualTo("OVER_LIMIT");
        assertThat(types.at("/0/params/0/type").asString()).isEqualTo("PERIOD");
        assertThat(types.at("/0/params/0/options/0/value").asString()).isEqualTo("RTD");

        // 内置规则在列表最前面，不能删、不能改类型，能停用、改参数
        JsonNode list = call(HttpMethod.GET, "/api/v1/alarm-rules?size=100", admin, null, 200).get("data");
        assertThat(list.at("/items/0/builtin").asBoolean()).isTrue();
        JsonNode offline = null;
        for (JsonNode r : list.get("items")) {
            if (r.get("id").asString().equals("120002")) {
                offline = r;
            }
        }
        assertThat(offline).isNotNull();
        assertThat(offline.get("type").asString()).isEqualTo("OFFLINE");
        assertThat(offline.at("/params/minutes").asInt()).isEqualTo(30);
        assertThat(offline.get("enabled").asBoolean()).isTrue();
        assertThat(offline.get("scope").asString()).isEqualTo("ALL");
        call(HttpMethod.DELETE, "/api/v1/alarm-rules/120002", admin, null, 409);
        call(HttpMethod.PUT, "/api/v1/alarm-rules/120002", admin, Map.of("name", "离线", "type", "CONSTANT"), 409);
        call(HttpMethod.PUT, "/api/v1/alarm-rules/120002", admin, Map.of("name", "离线 45 分钟", "type", "OFFLINE",
                "params", Map.of("minutes", 45), "level", 3), 200);
        JsonNode changed = call(HttpMethod.GET, "/api/v1/alarm-rules/120002", admin, null, 200).get("data");
        assertThat(changed.at("/params/minutes").asInt()).isEqualTo(45);
        assertThat(changed.at("/params/basis").asString()).isEqualTo("CONNECTION");
        call(HttpMethod.PUT, "/api/v1/alarm-rules/120002", admin, Map.of("name", "离线 30 分钟", "type", "OFFLINE",
                "params", Map.of("minutes", 30), "level", 2), 200);

        // 校验
        Unit u = unit(admin);
        call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "x", "type", "NOPE"), 400);
        call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "x", "type", "OFFLINE",
                "params", Map.of("minutes", 0)), 400);
        call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "x", "type", "OFFLINE",
                "params", Map.of("unknown", 1)), 400);
        call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "x", "type", "OFFLINE", "scope", "SITE"),
                400);
        call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "x", "type", "OFFLINE", "level", 4), 400);
        call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "x", "type", "FORWARD_DOWN",
                "scope", "SITE", "scopeIds", List.of(u.site())), 400);

        // 受限用户：只能选自己范围内的站点，只看到自己组织的规则
        String user = user(admin, u.org(), List.of("alarm-rule:manage"));
        Unit other = unit(admin);
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("name", "别人的站点");
        form.put("type", "OVER_LIMIT");
        form.put("scope", "SITE");
        form.put("scopeIds", List.of(other.site()));
        call(HttpMethod.POST, "/api/v1/alarm-rules", user, form, 403);
        form.put("scopeIds", List.of(u.site()));
        form.put("params", Map.of("period", "MINUTE"));
        long id = createdId(call(HttpMethod.POST, "/api/v1/alarm-rules", user, form, 200));
        JsonNode mine = call(HttpMethod.GET, "/api/v1/alarm-rules", user, null, 200).get("data");
        assertThat(mine.get("total").asInt()).isEqualTo(1);
        assertThat(mine.at("/items/0/id").asString()).isEqualTo(String.valueOf(id));
        assertThat(mine.at("/items/0/scopeIds/0").asString()).isEqualTo(String.valueOf(u.site()));
        assertThat(mine.at("/items/0/params/period").asString()).isEqualTo("MINUTE");
        assertThat(mine.at("/items/0/level").asInt()).isEqualTo(2);
        call(HttpMethod.GET, "/api/v1/alarm-rules/120001", user, null, 403);
        // 组织下还有规则：不能删
        call(HttpMethod.DELETE, "/api/v1/orgs/" + u.org(), admin, null, 409);
        call(HttpMethod.DELETE, "/api/v1/alarm-rules/" + id, user, null, 200);
        call(HttpMethod.GET, "/api/v1/alarm-rules/" + id, admin, null, 404);
    }
}
