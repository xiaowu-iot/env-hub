package io.github.xiaowuiot.env.platform.validity;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 完整性：两版标记映射、有效 / 无效 / 停运 / 缺数判定、登记之前和停用时不算、增量重算、日历和月汇总、权限。
 */
class ValidityTest extends IntegrationTestSupport {

    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ValidityService validity;
    @Autowired
    ZoneId zone;

    String admin;
    String s;

    @BeforeEach
    void setUp() throws Exception {
        admin = admin();
        s = suffix();
    }

    @Test
    void flagMappingDiffersByVersion() {
        assertThat(FlagRules.of("N", "2017")).isEqualTo(FlagRules.Status.VALID);
        assertThat(FlagRules.of(null, "2025")).isEqualTo(FlagRules.Status.VALID);
        for (String f : new String[]{"F", "M", "C"}) {
            assertThat(FlagRules.of(f, "2017")).isEqualTo(FlagRules.Status.STOPPED);
            assertThat(FlagRules.of(f, "2025")).isEqualTo(FlagRules.Status.STOPPED);
        }
        // B：2017 是通讯异常（无效），2025 是闷炉（停运类）
        assertThat(FlagRules.of("B", "2017")).isEqualTo(FlagRules.Status.INVALID);
        assertThat(FlagRules.of("B", "2025")).isEqualTo(FlagRules.Status.STOPPED);
        assertThat(FlagRules.of("Sd", "2025")).isEqualTo(FlagRules.Status.STOPPED);
        assertThat(FlagRules.of("Sd", "2017")).isEqualTo(FlagRules.Status.INVALID);
        assertThat(FlagRules.of("D", "2025")).isEqualTo(FlagRules.Status.INVALID);
        assertThat(FlagRules.of("T", "2017")).isEqualTo(FlagRules.Status.INVALID);
        assertThat(FlagRules.of("St", "2025")).isEqualTo(FlagRules.Status.INVALID);
        assertThat(FlagRules.of("S", "2005")).isEqualTo(FlagRules.Status.INVALID);
    }

    private DeviceRef dau(long siteId, String tail, Instant createdAt) throws Exception {
        String mn = ("VA" + s + tail + "000000000000000000000000").substring(0, 24);
        long id = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", "2017"), 200));
        jdbc.update("update eh_dau set created_at = ? where id = ?", LocalDateTime.ofInstant(createdAt,
                ZoneOffset.UTC), id);
        return new DeviceRef(mn, id, siteId, "站点", 1L);
    }

    private void hour(DeviceRef d, Instant t, String... codeFlag) {
        Map<String, Map<String, String>> values = new java.util.LinkedHashMap<>();
        for (int i = 0; i < codeFlag.length; i += 2) {
            values.put(codeFlag[i], Map.of("Avg", "1", "Flag", codeFlag[i + 1]));
        }
        bus.publish(new HubEvent.StatReported(d, "2017", "2061", HubEvent.Period.HOUR, t, false, false, null, values,
                Instant.now()));
    }

    private String status(long dauId, String code, Instant hour) {
        List<String> r = jdbc.queryForList("select status from eh_validity_hour where dau_id = ? and factor_code = ? "
                + "and hour_at = ?", String.class, dauId, code, LocalDateTime.ofInstant(hour, ZoneOffset.UTC));
        return r.isEmpty() ? null : r.getFirst();
    }

    @Test
    void hoursAreJudgedAndRecalculatedIncrementally() throws Exception {
        long siteId = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1,
                "name", "完整性" + s, "siteType", "WASTEWATER"), 200));
        call(HttpMethod.PUT, "/api/v1/sites/" + siteId + "/factors", admin, List.of(
                Map.of("factorCode", "w01018"), Map.of("factorCode", "w21003"),
                Map.of("factorCode", "w01001", "enabled", false)), 200);
        Instant now = clock.instant();
        Instant h0 = now.truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(6));
        // 数采仪是 h0 那个小时登记的：之前的小时不算
        DeviceRef d = dau(siteId, "A", h0.plus(Duration.ofMinutes(10)));
        hour(d, h0, "w01018", "N", "w21003", "N", "w01001", "N");
        hour(d, h0.plus(Duration.ofHours(1)), "w01018", "D");
        hour(d, h0.plus(Duration.ofHours(2)), "w01018", "M");
        // 小时数据入库后增量重算
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(status(d.dauId(), "w01018", h0)).isEqualTo("VALID");
            assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(1)))).isEqualTo("INVALID");
            assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(2)))).isEqualTo("STOPPED");
        });
        // 后台补算（启动 60 秒后跑）可能已经先把缺数的小时算出来了：先清掉，下面的手动重算才一定有变化
        jdbc.update("delete from eh_validity_hour where dau_id = ? and status = 'MISSING'", d.dauId());
        int changed = call(HttpMethod.POST, "/api/v1/validity/recalc", admin, Map.of("siteId", siteId,
                "begin", h0.minus(Duration.ofHours(3)).toString(), "end", now.toString()), 200).get("data").asInt();
        assertThat(changed).isGreaterThan(0);
        assertThat(status(d.dauId(), "w21003", h0)).isEqualTo("VALID");
        assertThat(status(d.dauId(), "w21003", h0.plus(Duration.ofHours(1)))).isEqualTo("MISSING");
        assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(3)))).isEqualTo("MISSING");
        // 登记之前、停用的因子、还在宽限期内的当前小时：不算
        assertThat(status(d.dauId(), "w01018", h0.minus(Duration.ofHours(1)))).isNull();
        assertThat(status(d.dauId(), "w01001", h0)).isNull();
        assertThat(status(d.dauId(), "w01018", now.truncatedTo(ChronoUnit.HOURS))).isNull();

        // 日历：h0 那一小时两个因子都有效；h0+1 有一个无效、一个缺数，取最差的缺数
        YearMonth ym = YearMonth.from(h0.atZone(zone));
        JsonNode cal = call(HttpMethod.GET, "/api/v1/validity?siteId=" + siteId + "&month=" + ym, admin, null, 200)
                .get("data");
        JsonNode cell = cal.get("days").get(h0.atZone(zone).getDayOfMonth() - 1).get("hours")
                .get(h0.atZone(zone).getHour());
        assertThat(cell.get("status").asString()).isEqualTo("VALID");
        Instant h1 = h0.plus(Duration.ofHours(1));
        if (YearMonth.from(h1.atZone(zone)).equals(ym)) {
            JsonNode c1 = cal.get("days").get(h1.atZone(zone).getDayOfMonth() - 1).get("hours")
                    .get(h1.atZone(zone).getHour());
            assertThat(c1.get("status").asString()).isEqualTo("MISSING");
            assertThat(c1.get("missingFactors").toString()).contains("w21003");
            assertThat(c1.get("invalidFactors").toString()).contains("w01018");
        }
        JsonNode summary = call(HttpMethod.GET, "/api/v1/validity/summary?month=" + ym, admin, null, 200)
                .get("data");
        JsonNode mine = null;
        for (JsonNode n : summary) {
            if (n.get("siteId").asString().equals(String.valueOf(siteId))) {
                mine = n;
            }
        }
        assertThat(mine).isNotNull();
        assertThat(mine.get("missingHours").asInt() + mine.get("invalidHours").asInt()
                + mine.get("stoppedHours").asInt()).isGreaterThan(0);

        // 补上缺的小时数据后重新判定
        hour(d, h0.plus(Duration.ofHours(3)), "w01018", "N", "w21003", "N");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(3)))).isEqualTo("VALID"));

        // 停用的数采仪不再记缺数
        jdbc.update("update eh_dau set status = 'DISABLED' where id = ?", d.dauId());
        validity.recompute(siteId, h0, now);
        assertThat(status(d.dauId(), "w21003", h0.plus(Duration.ofHours(1)))).isNull();
        assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(1)))).isEqualTo("INVALID");

        call(HttpMethod.GET, "/api/v1/validity?siteId=" + siteId + "&month=2026-13", admin, null, 400);
        call(HttpMethod.POST, "/api/v1/validity/recalc", admin, Map.of("siteId", siteId,
                "begin", now.minus(Duration.ofDays(40)).toString(), "end", now.toString()), 400);
    }

    @Test
    void restrictedUsersSeeOnlyTheirSites() throws Exception {
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "完" + s, "parentId", 1),
                200));
        long other = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1,
                "name", "别人" + s, "siteType", "AIR"), 200));
        long mine = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org,
                "name", "自己" + s, "siteType", "AIR"), 200));
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "val" + s,
                "name", "完整性" + s, "permissions", List.of("validity:view")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "v" + s, "displayName", "v",
                "password", "Passw0rd1", "orgId", org, "roleIds", List.of(role)), 200);
        String user = login("v" + s, "Passw0rd1");
        String month = YearMonth.from(clock.instant().atZone(zone)).toString();
        String list = call(HttpMethod.GET, "/api/v1/validity/summary?month=" + month, user, null, 200).toString();
        assertThat(list).contains("自己" + s).doesNotContain("别人" + s);
        call(HttpMethod.GET, "/api/v1/validity?siteId=" + other + "&month=" + month, user, null, 403);
        call(HttpMethod.GET, "/api/v1/validity?siteId=" + mine + "&month=" + month, user, null, 200);
        // 重算要 backfill:manage
        call(HttpMethod.POST, "/api/v1/validity/recalc", user, Map.of("siteId", mine,
                "begin", clock.instant().minusSeconds(3600).toString(), "end", clock.instant().toString()), 403);
    }
}
