package io.github.xiaowuiot.env.platform.emission;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.validity.ValidityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 排放量：小时数据入库、完整性重算后按附录 D 算小时、日排放量和日均值，和上报的 Cou 并列；补传后增量重算；权限。
 */
class EmissionTest extends IntegrationTestSupport {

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

    private long site(String type, List<Map<String, Object>> factors) throws Exception {
        long siteId = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1,
                "name", "排放量" + type + s, "siteType", type), 200));
        call(HttpMethod.PUT, "/api/v1/sites/" + siteId + "/factors", admin, factors, 200);
        return siteId;
    }

    private DeviceRef dau(long siteId, String tail, String version, Instant createdAt) throws Exception {
        String mn = ("EM" + s + tail + "000000000000000000000000").substring(0, 24);
        long id = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", version), 200));
        jdbc.update("update eh_dau set created_at = ? where id = ?", LocalDateTime.ofInstant(createdAt,
                ZoneOffset.UTC), id);
        return new DeviceRef(mn, id, siteId, "站点", 1L);
    }

    private void stat(DeviceRef d, HubEvent.Period period, Instant t, String... fields) {
        Map<String, Map<String, String>> values = new LinkedHashMap<>();
        for (int i = 0; i < fields.length; i += 2) {
            Map<String, String> f = new LinkedHashMap<>();
            for (String kv : fields[i + 1].split(";")) {
                String[] p = kv.split("=", 2);
                f.put(p[0], p[1]);
            }
            values.put(fields[i], f);
        }
        String cn = switch (period) {
            case DAY -> "2031";
            case HOUR -> "2061";
            default -> "2051";
        };
        bus.publish(new HubEvent.StatReported(d, "2025", cn, period, t, false, false, null, values, Instant.now()));
    }

    private int hourRows(long dauId) {
        int n = 0;
        for (String name : jdbc.queryForList("select table_name from information_schema.tables where "
                + "lower(table_name) like 'eh_stat_hour_%'", String.class)) {
            n += jdbc.queryForObject("select count(*) from " + name + " where dau_id = ?", Integer.class, dauId);
        }
        return n;
    }

    private static JsonNode at(JsonNode items, Instant t) {
        for (JsonNode n : items) {
            if (Instant.parse(n.get("dataTime").asString()).equals(t)) {
                return n.get("factors");
            }
        }
        return null;
    }

    @Test
    void wastewaterHourAndDayFollowAppendixD() throws Exception {
        long siteId = site("WASTEWATER", List.of(Map.of("factorCode", "w00000"), Map.of("factorCode", "w01018")));
        LocalDate day = LocalDate.ofInstant(clock.instant(), zone).minusDays(2);
        Instant d0 = day.atStartOfDay(zone).toInstant();
        DeviceRef d = dau(siteId, "W", "2025", d0);
        // 非连续排放：1~4 时排水，其余小时流量为零（8.2.1 f）g））
        String[][] hours = {{"40.1", "63.0", "17.5"}, {"32.0", "20.0", "5.6"}, {"55.0", "5.0", "1.4"},
                {"28.0", "40.0", "11.1"}};
        for (int h = 0; h < 24; h++) {
            Instant t = d0.plus(Duration.ofHours(h));
            if (h >= 1 && h <= 4) {
                String[] v = hours[h - 1];
                stat(d, HubEvent.Period.HOUR, t, "w00000", "Cou=" + v[1] + ";Avg=" + v[2] + ";Flag=N",
                        "w01018", "Avg=" + v[0] + ";Cou=2.53;Flag=N");
            } else {
                stat(d, HubEvent.Period.HOUR, t, "w00000", "Cou=0;Avg=0;Flag=N");
            }
        }
        // 上报的日数据
        stat(d, HubEvent.Period.DAY, d0, "w00000", "Cou=128.0;Flag=N", "w01018", "Avg=35.6;Cou=4.56;Flag=N");
        await().atMost(Duration.ofSeconds(20)).until(() -> hourRows(d.dauId()) == 28
                && jdbc.queryForObject("select count(*) from eh_stat_day where dau_id = ?", Integer.class,
                d.dauId()) == 2);
        validity.recompute(siteId, d0, d0.plus(Duration.ofHours(23)));

        String q = "/api/v1/emission?siteId=" + siteId + "&begin=" + d0 + "&end=" + d0.plus(Duration.ofHours(23));
        JsonNode page = call(HttpMethod.GET, q + "&period=HOUR&size=50", admin, null, 200).get("data");
        assertThat(page.get("total").asInt()).isEqualTo(24);
        JsonNode h1 = at(page.get("items"), d0.plus(Duration.ofHours(1)));
        // D.5：40.1 mg/L × 63.0 m³ × 10⁻³ = 2.5263 kg，上报的 2.53 并列
        JsonNode cod = h1.get("w01018");
        assertThat(cod.get("calcCou").decimalValue()).isEqualByComparingTo("2.5263");
        assertThat(cod.get("reportedCou").decimalValue()).isEqualByComparingTo("2.53");
        assertThat(cod.get("unit").asString()).isEqualTo("kg");
        assertThat(cod.get("avg").decimalValue()).isEqualByComparingTo("40.1");
        assertThat(cod.get("method").asString()).isEqualTo("D.5");
        assertThat(cod.get("volume").decimalValue()).isEqualByComparingTo("63.0");
        assertThat(cod.get("volumeSource").asString()).isEqualTo("COU");
        assertThat(cod.get("status").asString()).isEqualTo("VALID");
        // 流量：按平均流量算的小时水量和上报的累计值对照（17.5 L/s × 3600 s = 63.0 m³）
        JsonNode flow = h1.get("w00000");
        assertThat(flow.get("calcCou").decimalValue()).isEqualByComparingTo("63.0");
        assertThat(flow.get("reportedCou").decimalValue()).isEqualByComparingTo("63.0");
        assertThat(flow.get("method").asString()).isEqualTo("FLOW");
        // 流量为零的小时：不参与统计，排放量为 0
        JsonNode h6 = at(page.get("items"), d0.plus(Duration.ofHours(6)));
        assertThat(h6.get("w01018").get("status").asString()).isEqualTo("STOPPED");
        assertThat(h6.get("w01018").get("calcCou").decimalValue()).isEqualByComparingTo("0");

        JsonNode days = call(HttpMethod.GET, q + "&period=DAY", admin, null, 200).get("data").get("items");
        assertThat(days.size()).isEqualTo(1);
        JsonNode dayCod = days.get(0).get("factors").get("w01018");
        // D.6 日排放量 4.5613 kg；D.7 加权日均值 35.635156 mg/L；4 个有效小时 / 应获得 4 个
        assertThat(dayCod.get("calcCou").decimalValue()).isEqualByComparingTo("4.5613");
        assertThat(dayCod.get("avg").decimalValue()).isEqualByComparingTo("35.635156");
        assertThat(dayCod.get("reportedCou").decimalValue()).isEqualByComparingTo("4.56");
        assertThat(dayCod.get("reportedAvg").decimalValue()).isEqualByComparingTo("35.6");
        assertThat(dayCod.get("hours").asInt()).isEqualTo(4);
        assertThat(dayCod.get("method").asString()).isEqualTo("D.6/D.7");
        assertThat(dayCod.get("status").asString()).isEqualTo("VALID");
        assertThat(dayCod.get("fromValidData").asBoolean()).isTrue();
        // D.4 日排水量 128.0 m³
        JsonNode dayFlow = days.get(0).get("factors").get("w00000");
        assertThat(dayFlow.get("calcCou").decimalValue()).isEqualByComparingTo("128.0");
        assertThat(dayFlow.get("reportedCou").decimalValue()).isEqualByComparingTo("128.0");

        // 补传：第 2 小时的浓度改成 64.0，增量重算后小时、日都跟着变（0.64 → 1.28，日 4.5613 → 5.2013）
        stat(d, HubEvent.Period.HOUR, d0.plus(Duration.ofHours(2)), "w00000", "Cou=20.0;Avg=5.6;Flag=N",
                "w01018", "Avg=64.0;Flag=N");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                "select calc_cou from eh_emission_day where dau_id = ? and factor_code = 'w01018'",
                java.math.BigDecimal.class, d.dauId())).isEqualByComparingTo("5.2013"));

        call(HttpMethod.GET, q + "&period=MINUTE", admin, null, 400);
    }

    @Test
    void wasteGasUsesConcentrationTimesFlow() throws Exception {
        long siteId = site("WASTEGAS", List.of(Map.of("factorCode", "a00000"), Map.of("factorCode", "a21026")));
        LocalDate day = LocalDate.ofInstant(clock.instant(), zone).minusDays(2);
        Instant d0 = day.atStartOfDay(zone).toInstant();
        // 2017 版设备：有效性按简化规则，排放量照样算
        DeviceRef d = dau(siteId, "G", "2017", d0);
        stat(d, HubEvent.Period.HOUR, d0, "a00000", "Avg=2.5;Flag=N", "a21026", "Avg=35.0;Cou=0.32;Flag=N");
        stat(d, HubEvent.Period.HOUR, d0.plus(Duration.ofHours(1)), "a00000", "Avg=2.5;Flag=N",
                "a21026", "Avg=45.0;Flag=N");
        await().atMost(Duration.ofSeconds(20)).until(() -> hourRows(d.dauId()) == 4);
        validity.recompute(siteId, d0, d0.plus(Duration.ofHours(23)));
        String q = "/api/v1/emission?siteId=" + siteId + "&begin=" + d0 + "&end=" + d0.plus(Duration.ofHours(23));
        JsonNode h0 = at(call(HttpMethod.GET, q + "&period=HOUR", admin, null, 200).get("data").get("items"), d0);
        // 35.0 mg/m³ × (2.5 m³/s × 3600 s) × 10⁻⁶ = 0.315 kg
        assertThat(h0.get("a21026").get("calcCou").decimalValue()).isEqualByComparingTo("0.315");
        assertThat(h0.get("a21026").get("volumeSource").asString()).isEqualTo("AVG");
        assertThat(h0.get("a21026").get("method").asString()).isEqualTo("GAS");
        JsonNode dayRow = call(HttpMethod.GET, q + "&period=DAY", admin, null, 200).get("data").get("items").get(0)
                .get("factors").get("a21026");
        // 日排放量累加 0.315 + 0.405；日均值算术平均 40.0
        assertThat(dayRow.get("calcCou").decimalValue()).isEqualByComparingTo("0.72");
        assertThat(dayRow.get("avg").decimalValue()).isEqualByComparingTo("40");
        // 只有 2 个小时有数据，其余缺数：日数据无效
        assertThat(dayRow.get("status").asString()).isEqualTo("INVALID");
    }

    @Test
    void restrictedUsersCannotSeeOtherSites() throws Exception {
        long other = site("WASTEWATER", List.of(Map.of("factorCode", "w01018")));
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "排" + s, "parentId", 1),
                200));
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "em" + s,
                "name", "排放量" + s, "permissions", List.of("data:view")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "em" + s, "displayName", "em",
                "password", "Passw0rd1", "orgId", org, "roleIds", List.of(role)), 200);
        String user = login("em" + s, "Passw0rd1");
        Instant now = clock.instant();
        call(HttpMethod.GET, "/api/v1/emission?siteId=" + other + "&period=HOUR&begin=" + now.minusSeconds(3600)
                + "&end=" + now, user, null, 403);
    }
}
