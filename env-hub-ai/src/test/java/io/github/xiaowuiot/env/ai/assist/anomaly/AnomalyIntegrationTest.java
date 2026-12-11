package io.github.xiaowuiot.env.ai.assist.anomaly;

import io.github.xiaowuiot.env.ai.AiIntegrationTestSupport;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 数据异常研判接口：从分钟数据、同站工况参数、现场机信息里得出倾向并存档；数据范围之外的站点不能研判。
 */
class AnomalyIntegrationTest extends AiIntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    DataTables tables;

    @Test
    void constantValueDuringMaintenanceIsInstrument() throws Exception {
        String admin = admin();
        String s = suffix();
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "研" + s, "parentId", 1), 200));
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org, "name", "研判" + s,
                "siteType", "WASTEWATER"), 200));
        String mn = ("AN" + s + "0000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017"), 200));
        Instant begin = clock.instant().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(3));
        for (int i = 0; i < 120; i++) {
            Instant t = begin.plus(Duration.ofMinutes(i));
            double cod = i >= 40 && i < 90 ? 47.3 : 50 + 2 * Math.sin(i * 0.7);
            minute(dau, site, "w01018", t, Math.round(cod * 100) / 100.0, "N");
            minute(dau, site, "w00000", t, Math.round((20 + Math.sin(i * 0.9)) * 100) / 100.0, "N");
        }
        jdbc.update("insert into eh_site_info (id, dau_id, site_id, cn, info_type, pol_id, info_id, info_value, data_time, "
                        + "received_at) values (?, ?, ?, '3020', 'STATE', 'w01018', 'i12001', '1', ?, ?)", Ids.next(), dau,
                site, DbTimes.toDb(begin.plus(Duration.ofMinutes(39))), DbTimes.toDb(begin.plus(Duration.ofMinutes(39))));

        JsonNode r = call(HttpMethod.POST, "/api/v1/ai/anomaly", admin, Map.of("siteId", site, "factorCode", "w01018",
                "begin", begin.toString(), "end", begin.plus(Duration.ofMinutes(119)).toString()), 200).get("data");
        assertThat(r.get("period").asString()).isEqualTo("MINUTE");
        assertThat(r.get("tendency").asString()).isEqualTo("INSTRUMENT");
        List<String> codes = new ArrayList<>();
        r.get("reasons").forEach(x -> codes.add(x.get("code").asString()));
        assertThat(codes).contains("CONSTANT", "MAINTENANCE");
        assertThat(r.get("evidence").size()).isGreaterThan(0);
        assertThat(r.get("narrative").asString()).isNotBlank();
        assertThat(r.get("verdict").asString()).isNotBlank();

        JsonNode page = call(HttpMethod.GET, "/api/v1/ai/diagnoses?kind=ANOMALY&siteId=" + site, admin, null, 200)
                .get("data");
        assertThat(page.get("total").asLong()).isEqualTo(1);
        assertThat(page.get("items").get(0).get("outcome").asString()).isEqualTo("INSTRUMENT");
        assertThat(page.get("items").get(0).get("factorCode").asString()).isEqualTo("w01018");

        // 参数不全、时间段不对
        call(HttpMethod.POST, "/api/v1/ai/anomaly", admin, Map.of("siteId", site), 400);
        call(HttpMethod.POST, "/api/v1/ai/anomaly", admin, Map.of("siteId", site, "factorCode", "w01018",
                "begin", begin.toString(), "end", begin.minus(Duration.ofHours(1)).toString()), 400);

        // 别的组织的用户
        long other = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "外" + s, "parentId", 1), 200));
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "a" + s, "name", "研判" + s,
                "permissions", List.of("ai:use", "data:view")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "a" + s, "password", "Passw0rd!" + s,
                "displayName", "研判员" + s, "orgId", other, "roleIds", List.of(role)), 200);
        call(HttpMethod.POST, "/api/v1/ai/anomaly", login("a" + s, "Passw0rd!" + s), Map.of("siteId", site,
                "factorCode", "w01018", "begin", begin.toString(), "end", begin.plus(Duration.ofHours(1)).toString()), 403);
    }

    private void minute(long dau, long site, String code, Instant t, double v, String flag) {
        String table = tables.ensure(DataTables.Kind.MINUTE, t);
        jdbc.update("insert into " + table + " (dau_id, site_id, factor_code, data_time, v_avg, flag, refill, source, "
                        + "revision_count, received_at, updated_at) values (?, ?, ?, ?, ?, ?, false, 'UPLOAD', 0, ?, ?)",
                dau, site, code, DbTimes.toDb(t), v, flag, DbTimes.toDb(t), DbTimes.toDb(t));
    }
}
