package io.github.xiaowuiot.env.ai.patrol;

import io.github.xiaowuiot.env.AiTestApplication;
import io.github.xiaowuiot.env.ai.AiIntegrationTestSupport;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 运维值守接口：立即巡检得出离线、报警、转发、待激活等发现；按数据范围看报告；确认 / 忽略只能一次；定时巡检按开关和节点判断。
 */
class PatrolIntegrationTest extends AiIntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AiTestApplication.FakeLinks links;
    @Autowired
    PatrolService service;

    @Test
    void runViewAndHandle() throws Exception {
        String admin = admin();
        String s = suffix();
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "巡" + s, "parentId", 1), 200));
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org, "name", "巡检" + s,
                "siteType", "WASTEGAS"), 200));
        String mn = ("PT" + s + "0000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017"), 200));
        Instant now = clock.instant();
        jdbc.update("update eh_dau set created_at = ? where id = ?", DbTimes.toDb(now.minus(Duration.ofDays(5))), dau);
        jdbc.update("insert into eh_device_state (dau_id, online, connection_count, encrypted, key_expiring, last_seen, "
                + "updated_at) values (?, false, 0, false, false, ?, ?)", dau, DbTimes.toDb(now.minus(Duration.ofHours(3))),
                DbTimes.toDb(now));
        jdbc.update("insert into eh_alarm (id, rule_name, alarm_type, alarm_level, alarm_key, org_id, site_id, dau_id, mn, "
                        + "first_at, last_at, hits, status, created_at, updated_at) values (?, '离线', 'OFFLINE', 3, ?, ?, ?, ?, ?, "
                        + "?, ?, 1, 'OPEN', ?, ?)", Ids.next(), "k" + s, org, site, dau, mn,
                DbTimes.toDb(now.minus(Duration.ofHours(2))), DbTimes.toDb(now), DbTimes.toDb(now), DbTimes.toDb(now));
        jdbc.update("insert into eh_pending_device (id, kind, hw_sn, remote_addr, first_seen, last_seen, frame_count, status, "
                        + "created_at, updated_at, version) values (?, 'ACTIVATION', ?, '10.9.9.9:1', ?, ?, 1, 'NEW', ?, ?, 0)",
                Ids.next(), "HW" + s, DbTimes.toDb(now), DbTimes.toDb(now), DbTimes.toDb(now), DbTimes.toDb(now));
        links.set(List.of(new LinkStatus("forward", "77" + s, "省平台" + s, LinkStatus.State.DOWN, "连接被拒绝", now)));
        try {
            JsonNode r = call(HttpMethod.POST, "/api/v1/ai/patrol-reports/run", admin, null, 200).get("data");
            long reportId = r.get("id").asLong();
            assertThat(r.get("trigger").asString()).isEqualTo("MANUAL");
            assertThat(r.get("triggeredBy").asString()).isEqualTo("admin");
            assertThat(r.get("narrative").asString()).isNotBlank();
            assertThat(r.get("summary").get("dauCount").asInt()).isGreaterThan(0);
            List<JsonNode> mine = new ArrayList<>();
            List<String> kinds = new ArrayList<>();
            r.get("findings").forEach(f -> {
                kinds.add(f.get("kind").asString());
                JsonNode t = f.get("target");
                if (t != null && !t.isNull() && t.get("id") != null && (t.get("id").asLong() == dau
                        || t.get("id").asLong() == org)) {
                    mine.add(f);
                }
            });
            assertThat(kinds).contains("DAU_OFFLINE", "OPEN_ALARMS", "FORWARD_DOWN", "PENDING_ACTIVATION");
            JsonNode offline = mine.stream().filter(f -> f.get("kind").asString().equals("DAU_OFFLINE")).findFirst()
                    .orElseThrow();
            assertThat(offline.get("title").asString()).contains(mn);
            assertThat(offline.get("suggestion").asString()).isNotBlank();
            assertThat(offline.get("status").asString()).isEqualTo("OPEN");
            assertThat(offline.get("target").get("type").asString()).isEqualTo("DAU");

            // 列表、详情
            JsonNode page = call(HttpMethod.GET, "/api/v1/ai/patrol-reports?size=5", admin, null, 200).get("data");
            assertThat(page.get("items").get(0).get("id").asLong()).isEqualTo(reportId);
            JsonNode detail = call(HttpMethod.GET, "/api/v1/ai/patrol-reports/" + reportId, admin, null, 200).get("data");
            assertThat(detail.get("findings").size()).isEqualTo(r.get("findings").size());

            // 确认、再确认冲突、忽略
            long fid = offline.get("id").asLong();
            JsonNode done = call(HttpMethod.POST, "/api/v1/ai/patrol-findings/" + fid + "/confirm", admin,
                    Map.of("remark", "已通知现场"), 200).get("data");
            assertThat(done.get("status").asString()).isEqualTo("CONFIRMED");
            assertThat(done.get("handledBy").asString()).isEqualTo("admin");
            call(HttpMethod.POST, "/api/v1/ai/patrol-findings/" + fid + "/ignore", admin, null, 409);
            JsonNode alarm = mine.stream().filter(f -> f.get("kind").asString().equals("OPEN_ALARMS")).findFirst()
                    .orElseThrow();
            assertThat(call(HttpMethod.POST, "/api/v1/ai/patrol-findings/" + alarm.get("id").asLong() + "/ignore",
                    admin, null, 200).get("data").get("status").asString()).isEqualTo("IGNORED");

            // 受限用户：只看到自己组织的发现，看不到讲解；没有 patrol:manage 不能巡检、不能处理
            long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "p" + s, "name", "值守" + s,
                    "permissions", List.of("patrol:view")), 200));
            call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "p" + s, "password", "Passw0rd!" + s,
                    "displayName", "值守" + s, "orgId", org, "roleIds", List.of(role)), 200);
            String user = login("p" + s, "Passw0rd!" + s);
            JsonNode seen = call(HttpMethod.GET, "/api/v1/ai/patrol-reports/" + reportId, user, null, 200).get("data");
            assertThat(seen.get("narrative").isNull()).isTrue();
            assertThat(seen.get("findings").size()).isEqualTo(mine.size());
            assertThat(seen.get("summary").get("dauCount").asInt()).isEqualTo(1);
            assertThat(seen.get("summary").get("onlineCount").asInt()).isZero();
            call(HttpMethod.POST, "/api/v1/ai/patrol-reports/run", user, null, 403);
            call(HttpMethod.POST, "/api/v1/ai/patrol-findings/" + fid + "/confirm", user, null, 403);
            JsonNode list = call(HttpMethod.GET, "/api/v1/ai/patrol-reports", user, null, 200).get("data");
            assertThat(list.get("items").get(0).get("summary").get("dauCount").asInt()).isEqualTo(1);
        } finally {
            links.set(List.of());
        }
    }

    @Test
    void scheduledRunFollowsSwitchAndGuard() {
        Long before = jdbc.queryForObject("select count(*) from eh_ai_patrol_report where trigger_type = 'AUTO'", Long.class);
        service.scheduled();
        Long after = jdbc.queryForObject("select count(*) from eh_ai_patrol_report where trigger_type = 'AUTO'", Long.class);
        assertThat(after).isEqualTo(before + 1);

        // 不该本节点跑、或者关了定时巡检：什么都不做（碰不到数据库）
        PatrolProperties off = new PatrolProperties();
        new PatrolService(null, off, null, null, null, null, null, task -> false, null, null, null, null, 7, 20)
                .scheduled();
        off.setEnabled(false);
        new PatrolService(null, off, null, null, null, null, null, task -> true, null, null, null, null, 7, 20)
                .scheduled();
    }
}
