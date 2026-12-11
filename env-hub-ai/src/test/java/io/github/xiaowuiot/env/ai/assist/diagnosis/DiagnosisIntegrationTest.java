package io.github.xiaowuiot.env.ai.assist.diagnosis;

import io.github.xiaowuiot.env.ai.AiIntegrationTestSupport;
import io.github.xiaowuiot.env.core.common.Ids;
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
 * 接入诊断接口：从库里收集事实（状态、上下线、命令、密钥、未登记列表）得出结论并存档；按数据范围查记录；
 * 结果里没有访问密码。
 */
class DiagnosisIntegrationTest extends AiIntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;

    record Setup(long org, long site, long dau, String mn) {
    }

    Setup setup(String admin, String password) throws Exception {
        String s = suffix();
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "诊" + s, "parentId", 1), 200));
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org, "name", "诊断" + s,
                "siteType", "WASTEWATER"), 200));
        String mn = ("D1AG" + s + "00000000000000000000").substring(0, 24);
        Map<String, Object> form = new java.util.HashMap<>(Map.of("siteId", site, "mn", mn, "protocolVersion", "2017"));
        if (password != null) {
            form.put("password", password);
        }
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, form, 200));
        return new Setup(org, site, dau, mn);
    }

    @Test
    void offlineUnitWithReasonAndHistory() throws Exception {
        String admin = admin();
        Setup x = setup(admin, "Pw7731");
        Instant now = clock.instant();
        jdbc.update("insert into eh_device_state (dau_id, online, connection_count, encrypted, key_expiring, last_seen, "
                        + "last_rtd_at, remote_addr, updated_at) values (?, false, 0, false, false, ?, ?, ?, ?)", x.dau(),
                DbTimes.toDb(now.minus(Duration.ofHours(2))), DbTimes.toDb(now.minus(Duration.ofHours(2))),
                "10.1.1.1:5000", DbTimes.toDb(now));
        jdbc.update("insert into eh_online_log (id, dau_id, connection_id, remote_addr, online_at, offline_at, reason) "
                        + "values (?, ?, 'c1', '10.1.1.1:5000', ?, ?, '超时断开')", Ids.next(), x.dau(),
                DbTimes.toDb(now.minus(Duration.ofDays(1))), DbTimes.toDb(now.minus(Duration.ofHours(2))));
        for (int i = 0; i < 3; i++) {
            jdbc.update("insert into eh_command_record (id, dau_id, mn, cn, status, attempts, data_count, source, sent_at) "
                    + "values (?, ?, ?, '3012', 'TIMEOUT', 3, 0, 'WEB', ?)", Ids.next(), x.dau(), x.mn(),
                    DbTimes.toDb(now.minus(Duration.ofHours(3 + i))));
        }
        JsonNode r = call(HttpMethod.POST, "/api/v1/ai/diagnose/" + x.dau(), admin, null, 200).get("data");
        assertThat(r.get("level").asString()).isEqualTo("ERROR");
        List<String> codes = new ArrayList<>();
        r.get("causes").forEach(c -> codes.add(c.get("code").asString()));
        assertThat(codes).contains("OFFLINE", "COMMANDS_TIMEOUT");
        assertThat(r.get("verdict").asString()).isNotBlank();
        assertThat(r.get("narrative").asString()).isNotBlank();
        // 测试环境配了本地假模型：讲解由模型给出；发给模型的内容里同样没有访问密码
        assertThat(r.get("narrativeByModel").asBoolean()).isTrue();
        assertThat(MODEL.allBodies()).doesNotContain("Pw7731");
        assertThat(r.get("facts").get("mn").asString()).isEqualTo(x.mn());
        assertThat(r.get("facts").get("passwordRegistered").asBoolean()).isTrue();
        assertThat(r.toString()).doesNotContain("Pw7731");
        long id = r.get("id").asLong();
        assertThat(id).isPositive();

        JsonNode page = call(HttpMethod.GET, "/api/v1/ai/diagnoses?kind=ACCESS&dauId=" + x.dau(), admin, null, 200)
                .get("data");
        assertThat(page.get("total").asLong()).isEqualTo(1);
        JsonNode rec = page.get("items").get(0);
        assertThat(rec.get("id").asLong()).isEqualTo(id);
        assertThat(rec.get("outcome").asString()).isEqualTo("ERROR");
        assertThat(rec.get("result").get("causes").size()).isGreaterThan(0);
        assertThat(rec.get("createdBy").asString()).isEqualTo("admin");
        assertThat(rec.toString()).doesNotContain("Pw7731");
    }

    @Test
    void neverSeenAndMnCase() throws Exception {
        String admin = admin();
        Setup x = setup(admin, null);
        JsonNode r = call(HttpMethod.POST, "/api/v1/ai/diagnose/" + x.dau(), admin, null, 200).get("data");
        List<String> codes = new ArrayList<>();
        r.get("causes").forEach(c -> codes.add(c.get("code").asString()));
        assertThat(codes).contains("NEVER_SEEN", "NO_PASSWORD");

        // 设备报上来的 MN 是小写：进了未登记列表
        Instant now = clock.instant();
        jdbc.update("insert into eh_pending_device (id, kind, mn, remote_addr, policy, first_seen, last_seen, frame_count, "
                        + "status, created_at, updated_at, version) values (?, 'UNKNOWN', ?, '10.2.2.2:6000', 'PENDING', ?, ?, "
                        + "12, 'NEW', ?, ?, 0)", Ids.next(), x.mn().toLowerCase(), DbTimes.toDb(now.minus(Duration.ofHours(1))),
                DbTimes.toDb(now), DbTimes.toDb(now), DbTimes.toDb(now));
        JsonNode again = call(HttpMethod.POST, "/api/v1/ai/diagnose/" + x.dau(), admin, null, 200).get("data");
        assertThat(again.get("causes").get(0).get("code").asString()).isEqualTo("MN_CASE_MISMATCH");
    }

    @Test
    void scopeIsEnforced() throws Exception {
        String admin = admin();
        Setup mine = setup(admin, null);
        Setup other = setup(admin, null);
        call(HttpMethod.POST, "/api/v1/ai/diagnose/" + other.dau(), admin, null, 200);
        String s = suffix();
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "d" + s, "name", "诊断" + s,
                "permissions", List.of("ai:use", "dau:view")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "d" + s, "password", "Passw0rd!" + s,
                "displayName", "诊断员" + s, "orgId", mine.org(), "roleIds", List.of(role)), 200);
        String user = login("d" + s, "Passw0rd!" + s);
        call(HttpMethod.POST, "/api/v1/ai/diagnose/" + other.dau(), user, null, 403);
        call(HttpMethod.POST, "/api/v1/ai/diagnose/" + mine.dau(), user, null, 200);
        JsonNode page = call(HttpMethod.GET, "/api/v1/ai/diagnoses", user, null, 200).get("data");
        page.get("items").forEach(i -> assertThat(i.get("dauId").asLong()).isEqualTo(mine.dau()));
        assertThat(page.get("total").asLong()).isEqualTo(1);
        // 没有 dau:view 不能诊断
        long role2 = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "e" + s, "name", "仅 AI" + s,
                "permissions", List.of("ai:use")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "e" + s, "password", "Passw0rd!" + s,
                "displayName", "仅 AI" + s, "orgId", mine.org(), "roleIds", List.of(role2)), 200);
        call(HttpMethod.POST, "/api/v1/ai/diagnose/" + mine.dau(), login("e" + s, "Passw0rd!" + s), null, 403);
    }
}
