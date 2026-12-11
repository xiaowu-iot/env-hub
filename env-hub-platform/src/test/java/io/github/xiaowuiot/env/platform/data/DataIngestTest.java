package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 入库：幂等和修改留痕、补采回包标来源、跨月 / 跨年分表、分包合并、未知因子策略、现场机信息和设备标识、开机时间、保留清理。
 * 直接往总线上发事件（平台单独测试时没有接入层）。
 */
class DataIngestTest extends IntegrationTestSupport {

    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    DataTables tables;
    @Autowired
    DataRetentionJob retention;

    String admin;
    String s;
    long siteId;

    @BeforeEach
    void setUp() throws Exception {
        admin = admin();
        s = suffix();
        siteId = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "入库" + s,
                "siteType", "WASTEWATER"), 200));
    }

    private DeviceRef dau(String tail, String policy) throws Exception {
        String mn = ("IN" + s + tail + "000000000000000000000000").substring(0, 24);
        long id = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", "2017", "unknownFactorPolicy", policy), 200));
        assertThat(jdbc.queryForObject("select unknown_factor_policy from eh_dau where id = ?", String.class, id))
                .isEqualTo(policy);
        return new DeviceRef(mn, id, siteId, "入库" + s, 1L);
    }

    static Map<String, Map<String, String>> values(Object... kv) {
        java.util.LinkedHashMap<String, Map<String, String>> out = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            @SuppressWarnings("unchecked")
            Map<String, String> fields = (Map<String, String>) kv[i + 1];
            out.put((String) kv[i], fields);
        }
        return out;
    }

    private HubEvent.StatReported hour(DeviceRef d, Instant t, String avg, boolean fetched, Long commandId) {
        return new HubEvent.StatReported(d, "2017", "2061", HubEvent.Period.HOUR, t, false, fetched, commandId,
                values("w01018", Map.of("Avg", avg, "Min", "1", "Max", "99", "Flag", "N", "SampleTime", "x")),
                Instant.now());
    }

    private Map<String, Object> hourRow(long dauId, Instant t) {
        return jdbc.queryForMap("select * from " + DataTables.name(DataTables.Kind.HOUR, t)
                + " where dau_id = ? and factor_code = 'w01018' and data_time = ?", dauId, LocalDateTime.ofInstant(t,
                java.time.ZoneOffset.UTC));
    }

    @Test
    void statIsIdempotentAndRevisionsAreKept() throws Exception {
        DeviceRef d = dau("A", "KEEP");
        Instant t = Instant.parse("2026-03-01T02:00:00Z");
        bus.publish(hour(d, t, "10.5", false, null));
        // 行可能还没写进去（入库是异步批量的）：查不到时接着等
        await().atMost(Duration.ofSeconds(10)).ignoreExceptions()
                .untilAsserted(() -> assertThat(hourRow(d.dauId(), t).get("v_avg")).isNotNull());
        // 同样的数据再来一遍：不算修改
        bus.publish(hour(d, t, "10.5", false, null));
        // 补采回包覆盖：以后到的为准，旧值留痕
        bus.publish(hour(d, t, "12.25", true, 777L));
        await().atMost(Duration.ofSeconds(10)).ignoreExceptions().untilAsserted(() -> {
            Map<String, Object> row = hourRow(d.dauId(), t);
            assertThat((BigDecimal) row.get("v_avg")).isEqualByComparingTo("12.25");
            assertThat(row.get("source")).isEqualTo("FETCH");
            assertThat(((Number) row.get("command_id")).longValue()).isEqualTo(777L);
            assertThat(((Number) row.get("revision_count")).intValue()).isEqualTo(1);
            assertThat(row.get("ext").toString()).contains("SampleTime");
        });
        List<Map<String, Object>> revisions = jdbc.queryForList("select * from eh_stat_revision where dau_id = ?",
                d.dauId());
        assertThat(revisions).hasSize(1);
        assertThat((BigDecimal) revisions.getFirst().get("v_avg")).isEqualByComparingTo("10.5");
        assertThat(revisions.getFirst().get("source")).isEqualTo("UPLOAD");
        assertThat(revisions.getFirst().get("new_source")).isEqualTo("FETCH");
        assertThat(revisions.getFirst().get("period")).isEqualTo("HOUR");
    }

    @Test
    void partitionsAcrossMonthsAndYearsAndMergesSplitPackets() throws Exception {
        DeviceRef d = dau("B", "KEEP");
        Instant dec = Instant.parse("2025-12-31T23:59:30Z");
        Instant jan = Instant.parse("2026-01-01T00:00:30Z");
        bus.publish(new HubEvent.RtdReported(d, "2017", dec, false, values("w01018", Map.of("Rtd", "1.0",
                "Flag", "N")), Instant.now()));
        // 同一 DataTime 分两包：合并成一行
        bus.publish(new HubEvent.RtdReported(d, "2017", jan, false, values("w01018", Map.of("Rtd", "2.0",
                "Flag", "N")), Instant.now()));
        bus.publish(new HubEvent.RtdReported(d, "2017", jan, true, values("w21003", Map.of("Rtd", "0.3",
                "Flag", "D")), Instant.now()));
        bus.publish(hour(d, Instant.parse("2025-12-31T23:00:00Z"), "1", false, null));
        bus.publish(hour(d, Instant.parse("2026-01-01T00:00:00Z"), "2", false, null));
        await().atMost(Duration.ofSeconds(10)).ignoreExceptions().untilAsserted(() -> {
            assertThat(jdbc.queryForObject("select count(*) from eh_rtd_202512 where dau_id = ?", Long.class,
                    d.dauId())).isEqualTo(1);
            Map<String, Object> row = jdbc.queryForMap("select * from eh_rtd_202601 where dau_id = ?", d.dauId());
            assertThat(row.get("data_json").toString()).contains("w01018").contains("w21003");
            assertThat(row.get("flag_summary")).isEqualTo("w21003");
            assertThat(jdbc.queryForObject("select count(*) from eh_stat_hour_2025 where dau_id = ?", Long.class,
                    d.dauId())).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from eh_stat_hour_2026 where dau_id = ?", Long.class,
                    d.dauId())).isEqualTo(1);
        });
        assertThat(tables.tablesBetween(DataTables.Kind.RTD, Instant.parse("2025-11-01T00:00:00Z"),
                Instant.parse("2026-02-10T00:00:00Z"))).contains("eh_rtd_202512", "eh_rtd_202601")
                .doesNotContain("eh_rtd_202511");
    }

    @Test
    void unknownFactorsSiteInfoAndBootTime() throws Exception {
        DeviceRef drop = dau("C", "DROP");
        Instant t = Instant.parse("2026-04-02T05:00:00Z");
        bus.publish(new HubEvent.RtdReported(drop, "2017", t, false, values("w01018", Map.of("Rtd", "1"),
                "zz9999", Map.of("Rtd", "5")), Instant.now()));
        // 3020：因子 → i 编码 → 值；3019：设备唯一标识，自动补全监测设备
        bus.publish(new HubEvent.SiteInfoReported(drop, "2017", "3020", t, values("w01018",
                Map.of("i11001", "//清洗//", "i12001", "1", "i13004", "168.0")), Instant.now()));
        String sn = ("SN" + s + "0000000000000000000000").substring(0, 24);
        bus.publish(new HubEvent.SiteInfoReported(drop, "2017", "3019", t, values("w01018", Map.of("SN", sn)),
                Instant.now()));
        jdbc.update("insert into eh_device_state (dau_id, online, connection_count, encrypted, key_expiring, "
                + "updated_at) values (?, false, 0, false, false, ?)", drop.dauId(), LocalDateTime.now());
        bus.publish(new HubEvent.OtherDataReported(drop, "2017", "2081", t, false,
                values("", Map.of("RestartTime", "20260402120000")), Instant.now()));
        // 几类数据各自异步入库：还没写到的行 queryForObject 会抛异常，等到都写完再判断
        await().atMost(Duration.ofSeconds(10)).ignoreExceptions().untilAsserted(() -> {
            String data = jdbc.queryForObject("select data_json from eh_rtd_202604 where dau_id = ?", String.class,
                    drop.dauId());
            assertThat(data).contains("w01018").doesNotContain("zz9999");
            assertThat(jdbc.queryForList("select info_type from eh_site_info where dau_id = ? and cn = '3020' "
                    + "order by info_id", String.class, drop.dauId())).containsExactly("LOG", "STATE", "PARAM");
            assertThat(jdbc.queryForObject("select sn from eh_instrument where dau_id = ? and factor_code = 'w01018'",
                    String.class, drop.dauId())).isEqualTo(sn);
            // 开机时间按北京时间解析
            assertThat(jdbc.queryForObject("select boot_at from eh_device_state where dau_id = ?",
                    LocalDateTime.class, drop.dauId())).isEqualTo(LocalDateTime.parse("2026-04-02T04:00:00"));
            assertThat(jdbc.queryForObject("select count(*) from eh_other_data where dau_id = ? and cn = '2081'",
                    Long.class, drop.dauId())).isEqualTo(1);
        });
        // 同一条信息再来一遍不重复
        bus.publish(new HubEvent.SiteInfoReported(drop, "2017", "3020", t, values("w01018",
                Map.of("i12001", "1")), Instant.now()));
        Thread.sleep(800);
        assertThat(jdbc.queryForObject("select count(*) from eh_site_info where dau_id = ? and cn = '3020'",
                Long.class, drop.dauId())).isEqualTo(3);
    }

    @Test
    void retentionDropsWholeExpiredMonths() {
        Instant old = clock.instant().minus(Duration.ofDays(200));
        String table = tables.ensure(DataTables.Kind.RTD, old);
        String current = tables.ensure(DataTables.Kind.RTD, clock.instant());
        assertThat(tables.list(DataTables.Kind.RTD)).contains(table, current);
        retention.purge();
        assertThat(tables.list(DataTables.Kind.RTD)).doesNotContain(table).contains(current);
    }

    @Test
    void retentionDeletesExpiredOtherDataRows() {
        long dauId = 9_000_000_000L + Math.abs(s.hashCode() % 1_000_000);
        Object old = DbTimes.toDb(clock.instant().minus(Duration.ofDays(500)));
        Object recent = DbTimes.toDb(clock.instant().minus(Duration.ofDays(5)));
        String insert = "insert into eh_other_data (id, dau_id, cn, data_time, received_at, data_json) "
                + "values (?, ?, '2021', ?, ?, '{}')";
        jdbc.update(insert, dauId, dauId, old, old);
        jdbc.update(insert, dauId + 1, dauId, recent, recent);
        assertThat(retention.purgeRows("eh_other_data", 400)).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForList("select id from eh_other_data where dau_id = ?", Long.class, dauId))
                .containsExactly(dauId + 1);
        assertThat(retention.purgeRows("eh_other_data", 0)).isZero();
    }

    @Test
    void ddlFollowsDialect() {
        List<String> mysql = DataTables.ddl(DataTables.Kind.MINUTE, "eh_stat_minute_202601", DataTables.Dialect.MYSQL);
        assertThat(mysql).hasSize(1);
        assertThat(mysql.getFirst()).contains("CREATE TABLE IF NOT EXISTS eh_stat_minute_202601")
                .contains("KEY idx_eh_stat_minute_202601_dau (dau_id, data_time)").contains("ENGINE=InnoDB")
                .contains("DATETIME(3)");
        List<String> h2 = DataTables.ddl(DataTables.Kind.RTD, "eh_rtd_202601", DataTables.Dialect.H2);
        assertThat(h2).hasSize(2);
        assertThat(h2.get(1)).startsWith("CREATE INDEX IF NOT EXISTS idx_eh_rtd_202601_site");
        assertThat(DataTables.name(DataTables.Kind.HOUR, Instant.parse("2026-12-31T23:00:00Z")))
                .isEqualTo("eh_stat_hour_2026");
    }
}
