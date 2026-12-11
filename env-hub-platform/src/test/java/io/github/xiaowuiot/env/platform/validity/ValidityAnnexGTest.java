package io.github.xiaowuiot.env.platform.validity;

import io.github.xiaowuiot.env.core.common.Ids;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 2025 版设备按附录 G 判定（数据组、流量为零、45 个有效分钟、修正值保留原值）、判定明细和有效传输率接口、
 * 按启用 / 停用记录还原停用区间。
 */
class ValidityAnnexGTest extends IntegrationTestSupport {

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
                "name", "附录G" + type + s, "siteType", type), 200));
        call(HttpMethod.PUT, "/api/v1/sites/" + siteId + "/factors", admin, factors, 200);
        return siteId;
    }

    private DeviceRef dau(long siteId, String tail, String version, Instant createdAt) throws Exception {
        String mn = ("VG" + s + tail + "000000000000000000000000").substring(0, 24);
        long id = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", version), 200));
        jdbc.update("update eh_dau set created_at = ? where id = ?", LocalDateTime.ofInstant(createdAt,
                ZoneOffset.UTC), id);
        return new DeviceRef(mn, id, siteId, "站点", 1L);
    }

    /** 发一条统计数据：fields 是「因子, 字段=值;字段=值」两个一组。 */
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
        bus.publish(new HubEvent.StatReported(d, "2025", period == HubEvent.Period.HOUR ? "2061" : "2051", period, t,
                false, false, null, values, Instant.now()));
    }

    private String status(long dauId, String code, Instant hour) {
        List<String> r = jdbc.queryForList("select status from eh_validity_hour where dau_id = ? and factor_code = ? "
                + "and hour_at = ?", String.class, dauId, code, LocalDateTime.ofInstant(hour, ZoneOffset.UTC));
        return r.isEmpty() ? null : r.getFirst();
    }

    private int rows(String table, long dauId, HubEvent.Period period) {
        String t = period == HubEvent.Period.MINUTE ? "eh_stat_minute_" : "eh_stat_hour_";
        int n = 0;
        for (String name : jdbc.queryForList("select table_name from information_schema.tables where "
                + "lower(table_name) like ?", String.class, t + "%")) {
            n += jdbc.queryForObject("select count(*) from " + name + " where dau_id = ?", Integer.class, dauId);
        }
        return n;
    }

    @Test
    void wastewaterGroupsAndZeroFlow() throws Exception {
        long siteId = site("WASTEWATER", List.of(Map.of("factorCode", "w00000"), Map.of("factorCode", "w01018"),
                Map.of("factorCode", "w01001")));
        Instant h0 = clock.instant().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(8));
        DeviceRef d = dau(siteId, "W", "2025", h0);
        // h0：表 C.21 的小时数据，都有效
        stat(d, HubEvent.Period.HOUR, h0, "w00000", "Cou=63.0;Min=16.4;Avg=17.5;Max=20.1;Flag=N",
                "w01001", "Min=7.1;Max=7.8;Flag=N", "w01018", "Avg=40.1;Flag=N");
        // h1：流量故障，化学需氧量所在的数据组无效；pH 15 不合理
        stat(d, HubEvent.Period.HOUR, h0.plus(Duration.ofHours(1)), "w00000", "Cou=60.0;Avg=16.7;Flag=D",
                "w01001", "Min=7.0;Max=15;Flag=N", "w01018", "Avg=38.0;Flag=N");
        // h2：停排，流量为零：都不参与统计
        stat(d, HubEvent.Period.HOUR, h0.plus(Duration.ofHours(2)), "w00000", "Cou=0;Avg=0;Flag=N");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(status(d.dauId(), "w01018", h0)).isEqualTo("VALID");
            assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(1)))).isEqualTo("INVALID");
            assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(2)))).isEqualTo("STOPPED");
        });
        assertThat(status(d.dauId(), "w01001", h0)).isEqualTo("VALID");
        assertThat(status(d.dauId(), "w01001", h0.plus(Duration.ofHours(1)))).isEqualTo("INVALID");
        assertThat(status(d.dauId(), "w00000", h0.plus(Duration.ofHours(2)))).isEqualTo("STOPPED");
        assertThat(status(d.dauId(), "w01001", h0.plus(Duration.ofHours(2)))).isEqualTo("STOPPED");

        JsonNode detail = call(HttpMethod.GET, "/api/v1/validity/detail?siteId=" + siteId + "&hour="
                + h0.plus(Duration.ofHours(1)).plusSeconds(1800), admin, null, 200).get("data");
        Map<String, JsonNode> byCode = new LinkedHashMap<>();
        detail.forEach(n -> byCode.put(n.get("factorCode").asString(), n));
        assertThat(byCode).containsKeys("w00000", "w01018", "w01001");
        assertThat(byCode.get("w01018").get("reason").asString()).isEqualTo("GROUP_FLOW_INVALID");
        assertThat(byCode.get("w01018").get("reasonText").asString()).contains("流量无效");
        assertThat(byCode.get("w01018").get("factorName").asString()).isEqualTo("化学需氧量");
        assertThat(byCode.get("w01018").get("originalValue").decimalValue()).isEqualByComparingTo("38.0");
        assertThat(byCode.get("w00000").get("flag").asString()).isEqualTo("D");
        assertThat(byCode.get("w01001").get("reason").asString()).isEqualTo("PH_RANGE");
        assertThat(byCode.get("w00000").get("mn").asString()).isEqualTo(d.mn());

        // 有效传输率：停排的小时不算应传；h3 以后缺数
        validity.recompute(siteId, h0, clock.instant());
        String month = YearMonth.from(h0.atZone(zone)).toString();
        JsonNode rate = call(HttpMethod.GET, "/api/v1/validity/rate?siteId=" + siteId + "&month=" + month, admin,
                null, 200).get("data");
        JsonNode cod = null;
        for (JsonNode n : rate.get("details")) {
            if ("w01018".equals(n.get("factorCode").asString())) {
                cod = n;
            }
        }
        assertThat(cod).isNotNull();
        if (YearMonth.from(clock.instant().minus(Duration.ofHours(2)).atZone(zone)).toString().equals(month)) {
            // 化学需氧量：h0 有效、h1 无效、h2 停排，h3 起到宽限期前都缺数
            assertThat(cod.get("validHours").asInt()).isEqualTo(1);
            assertThat(cod.get("invalidHours").asInt()).isEqualTo(1);
            assertThat(cod.get("stoppedHours").asInt()).isEqualTo(1);
            int missing = cod.get("missingHours").asInt();
            assertThat(missing).isGreaterThan(0);
            assertThat(cod.get("expectedHours").asInt()).isEqualTo(2 + missing);
            assertThat(cod.get("receivedHours").asInt()).isEqualTo(2);
            assertThat(cod.get("validRate").decimalValue()).isEqualByComparingTo("50.0");
        }
        assertThat(rate.get("transmissionValidRate").isNull()).isFalse();
        call(HttpMethod.GET, "/api/v1/validity/rate?siteId=" + siteId + "&month=2026-13", admin, null, 400);
    }

    @Test
    void wasteGasMinutesAndCorrections() throws Exception {
        long siteId = site("WASTEGAS", List.of(Map.of("factorCode", "a21026"), Map.of("factorCode", "a19001")));
        Instant h0 = clock.instant().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(6));
        DeviceRef d = dau(siteId, "G", "2025", h0);
        // 量程上限 500（监测设备台账）
        jdbc.update("insert into eh_instrument (id, dau_id, sn, factor_code, range_upper, created_at, updated_at, "
                        + "version) values (?, ?, ?, ?, ?, ?, ?, 0)", Ids.next(), d.dauId(), "SN" + s, "a21026", 500,
                LocalDateTime.now(), LocalDateTime.now());
        Instant h1 = h0.plus(Duration.ofHours(1));
        Instant h2 = h0.plus(Duration.ofHours(2));
        // h0：50 个有效分钟（8:10~8:20 校准 10 个标 C）；h1：只有 44 个；h2：50 个。
        // 统计时段左闭右开（8.1.1 f））：h2 整点那一分钟属于 h2，算进 h1 的话 h1 就够 45 个了
        for (int m = 0; m < 60; m++) {
            stat(d, HubEvent.Period.MINUTE, h0.plus(Duration.ofMinutes(m)), "a21026",
                    "Avg=1;Flag=" + (m >= 10 && m < 20 ? "C" : "N"));
            stat(d, HubEvent.Period.MINUTE, h1.plus(Duration.ofMinutes(m)), "a21026",
                    "Avg=1;Flag=" + (m >= 10 && m < 26 ? "C" : "N"));
            if (m < 50) {
                stat(d, HubEvent.Period.MINUTE, h2.plus(Duration.ofMinutes(m)), "a21026", "Avg=520;Flag=N");
            }
        }
        // h0：零点漂移 -3.2，修正为 0.5；h1：分钟数不够；h2：超量程 T，按量程上限修正
        stat(d, HubEvent.Period.HOUR, h0, "a21026", "Avg=-3.2;Flag=N", "a19001", "Avg=10.5;Flag=N");
        stat(d, HubEvent.Period.HOUR, h1, "a21026", "Avg=35.0;Flag=N", "a19001", "Avg=26;Flag=N");
        stat(d, HubEvent.Period.HOUR, h2, "a21026", "Avg=520;Flag=T", "a19001", "Avg=10.5;Flag=N");
        await().atMost(Duration.ofSeconds(20)).until(() -> rows("", d.dauId(), HubEvent.Period.HOUR) == 6
                && rows("", d.dauId(), HubEvent.Period.MINUTE) == 170);
        validity.recompute(siteId, h0, h2);
        assertThat(status(d.dauId(), "a21026", h0)).isEqualTo("CORRECTED");
        assertThat(status(d.dauId(), "a21026", h1)).isEqualTo("INVALID");
        assertThat(status(d.dauId(), "a21026", h2)).isEqualTo("CORRECTED");
        // 氧含量不是主要污染物，不看分钟数；h1 的 26% 超过 25%
        assertThat(status(d.dauId(), "a19001", h0)).isEqualTo("VALID");
        assertThat(status(d.dauId(), "a19001", h1)).isEqualTo("INVALID");
        Map<String, Object> c0 = jdbc.queryForMap("select reason, original_value, corrected_value, flag from "
                + "eh_validity_hour where dau_id = ? and factor_code = 'a21026' and hour_at = ?", d.dauId(),
                LocalDateTime.ofInstant(h0, ZoneOffset.UTC));
        assertThat(c0.get("reason")).isEqualTo("ZERO_DRIFT");
        assertThat((java.math.BigDecimal) c0.get("original_value")).isEqualByComparingTo("-3.2");
        assertThat((java.math.BigDecimal) c0.get("corrected_value")).isEqualByComparingTo("0.5");
        assertThat(jdbc.queryForObject("select reason from eh_validity_hour where dau_id = ? and factor_code = "
                + "'a21026' and hour_at = ?", String.class, d.dauId(), LocalDateTime.ofInstant(h1, ZoneOffset.UTC)))
                .isEqualTo("MINUTES:44");
        assertThat(jdbc.queryForObject("select reason from eh_validity_hour where dau_id = ? and factor_code = "
                + "'a21026' and hour_at = ?", String.class, d.dauId(), LocalDateTime.ofInstant(h2, ZoneOffset.UTC)))
                .isEqualTo("FLAG:T;OVER_RANGE");

        // 日历：修正过的小时 status = CORRECTED、corrected = true
        YearMonth ym = YearMonth.from(h0.atZone(zone));
        JsonNode cal = call(HttpMethod.GET, "/api/v1/validity?siteId=" + siteId + "&month=" + ym, admin, null, 200)
                .get("data");
        JsonNode cell = cal.get("days").get(h0.atZone(zone).getDayOfMonth() - 1).get("hours")
                .get(h0.atZone(zone).getHour());
        assertThat(cell.get("status").asString()).isEqualTo("CORRECTED");
        assertThat(cell.get("corrected").asBoolean()).isTrue();
        assertThat(cell.get("correctedFactors").toString()).contains("a21026");
        // 明细里的修正值
        JsonNode detail = call(HttpMethod.GET, "/api/v1/validity/detail?siteId=" + siteId + "&hour=" + h0, admin,
                null, 200).get("data");
        JsonNode so2 = null;
        for (JsonNode n : detail) {
            if ("a21026".equals(n.get("factorCode").asString())) {
                so2 = n;
            }
        }
        assertThat(so2.get("status").asString()).isEqualTo("CORRECTED");
        assertThat(so2.get("correctedValue").decimalValue()).isEqualByComparingTo("0.5");
        // 月汇总：修正过的算有效
        JsonNode summary = call(HttpMethod.GET, "/api/v1/validity/summary?month=" + ym, admin, null, 200)
                .get("data");
        for (JsonNode n : summary) {
            if (n.get("siteId").asString().equals(String.valueOf(siteId))) {
                assertThat(n.get("correctedHours").asInt()).isGreaterThanOrEqualTo(1);
                assertThat(n.get("validHours").asInt()).isGreaterThanOrEqualTo(n.get("correctedHours").asInt());
            }
        }
    }

    @Test
    void disabledIntervalsKeepEarlierMissingHours() throws Exception {
        long siteId = site("WASTEWATER", List.of(Map.of("factorCode", "w01018")));
        Instant h0 = clock.instant().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(8));
        DeviceRef d = dau(siteId, "S", "2017", h0);
        // 登记有记录
        assertThat(jdbc.queryForObject("select count(*) from eh_dau_status_log where dau_id = ? and action = "
                + "'REGISTER'", Integer.class, d.dauId())).isEqualTo(1);
        // 停用、启用走接口也记一条；重复停用不记
        call(HttpMethod.POST, "/api/v1/daus/" + d.dauId() + "/disable", admin, null, 200);
        call(HttpMethod.POST, "/api/v1/daus/" + d.dauId() + "/disable", admin, null, 200);
        assertThat(jdbc.queryForList("select action from eh_dau_status_log where dau_id = ? order by changed_at, id",
                String.class, d.dauId())).containsExactly("REGISTER", "DISABLE");
        assertThat(jdbc.queryForObject("select operator from eh_dau_status_log where dau_id = ? and action = "
                + "'DISABLE'", String.class, d.dauId())).isEqualTo("admin");
        // 换成一段确定的历史：h0+2:30 停用、h0+4:00 启用，之后一直在用
        jdbc.update("delete from eh_dau_status_log where dau_id = ?", d.dauId());
        jdbc.update("update eh_dau set status = 'ACTIVE' where id = ?", d.dauId());
        log(d.dauId(), "DISABLE", h0.plus(Duration.ofMinutes(150)));
        log(d.dauId(), "ENABLE", h0.plus(Duration.ofHours(4)));
        validity.recompute(siteId, h0, clock.instant());
        assertThat(status(d.dauId(), "w01018", h0)).isEqualTo("MISSING");
        assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(1)))).isEqualTo("MISSING");
        // 小时中间停用的那一小时、停用期间：不记缺数
        assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(2)))).isNull();
        assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(3)))).isNull();
        assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(4)))).isEqualTo("MISSING");
        // 现在停用着：停用之前的缺数保留（以前重算会全部抹掉）
        jdbc.update("update eh_dau set status = 'DISABLED' where id = ?", d.dauId());
        log(d.dauId(), "DISABLE", h0.plus(Duration.ofHours(6)));
        validity.recompute(siteId, h0, clock.instant());
        assertThat(status(d.dauId(), "w01018", h0)).isEqualTo("MISSING");
        assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(5)))).isEqualTo("MISSING");
        assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(6)))).isNull();
        // 停用期间收到的数据照样判定（2017 版按简化规则）
        stat(d, HubEvent.Period.HOUR, h0.plus(Duration.ofHours(3)), "w01018", "Avg=1;Flag=N");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(status(d.dauId(), "w01018", h0.plus(Duration.ofHours(3)))).isEqualTo("VALID"));
        assertThat(jdbc.queryForObject("select reason from eh_validity_hour where dau_id = ? and hour_at = ?",
                String.class, d.dauId(), LocalDateTime.ofInstant(h0.plus(Duration.ofHours(3)), ZoneOffset.UTC)))
                .isEqualTo("SIMPLE_RULE");
    }

    private void log(long dauId, String action, Instant at) {
        jdbc.update("insert into eh_dau_status_log (id, dau_id, action, status, changed_at, operator) values "
                        + "(?, ?, ?, ?, ?, 'test')", Ids.next(), dauId, action,
                "ENABLE".equals(action) ? "ACTIVE" : "DISABLED", LocalDateTime.ofInstant(at, ZoneOffset.UTC));
    }
}
