package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 查询和导出：最新值与超限、曲线和降采样、跨月分页、统计宽表和修改历史、按版本解释 i 编码、导出和上限、数据范围。
 */
class DataQueryTest extends IntegrationTestSupport {

    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    DataTables tables;

    String admin;
    String s;

    @BeforeEach
    void setUp() throws Exception {
        admin = admin();
        s = suffix();
    }

    private long site(long orgId, String name) throws Exception {
        return createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", orgId, "name", name,
                "siteType", "WASTEWATER"), 200));
    }

    private DeviceRef dau(long siteId, String tail, String version, boolean online) throws Exception {
        String mn = ("QY" + s + tail + "000000000000000000000000").substring(0, 24);
        long id = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", version), 200));
        jdbc.update("insert into eh_device_state (dau_id, online, connection_count, encrypted, key_expiring, "
                + "protocol_version, updated_at) values (?, ?, 0, false, false, ?, ?)", id, online, version,
                LocalDateTime.now());
        return new DeviceRef(mn, id, siteId, "站点", 1L);
    }

    private static String q(Instant t) {
        return t.toString();
    }

    private void eventually(Runnable check) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(check::run);
    }

    @Test
    void latestMarksOverLimitAndRespectsScope() throws Exception {
        long siteId = site(1, "最新" + s);
        DeviceRef d = dau(siteId, "A", "2017", true);
        call(HttpMethod.PUT, "/api/v1/sites/" + siteId + "/factors", admin, List.of(
                Map.of("factorCode", "w01018", "upperLimit", 50, "unit", "mg/L"),
                Map.of("factorCode", "w21003", "upperLimit", 5),
                Map.of("factorCode", "w01001", "upperLimit", 9, "lowerLimit", 6, "enabled", false)), 200);
        Instant t = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        bus.publish(new HubEvent.RtdReported(d, "2017", t, false, DataIngestTest.values(
                "w01018", Map.of("Rtd", "60.5", "Flag", "N"),
                "w21003", Map.of("Rtd", "9", "Flag", "D"),
                "w01001", Map.of("Rtd", "7.1", "Flag", "N")), Instant.now()));
        eventually(() -> {
            try {
                JsonNode site = call(HttpMethod.GET, "/api/v1/data/latest?siteIds=" + siteId, admin, null, 200)
                        .at("/data/0");
                assertThat(site.get("state").asString()).isEqualTo("OVER");
                assertThat(site.get("online").asBoolean()).isTrue();
                assertThat(site.at("/daus/0/mn").asString()).isEqualTo(d.mn());
                JsonNode factors = site.get("factors");
                // 停用的因子不显示；标记不是 N 的不判超限
                assertThat(factors).hasSize(2);
                assertThat(factors.get(0).get("factorCode").asString()).isEqualTo("w01018");
                assertThat(factors.get(0).get("value").asString()).isEqualTo("60.5");
                assertThat(factors.get(0).get("unit").asString()).isEqualTo("mg/L");
                assertThat(factors.get(0).get("overLimit").asBoolean()).isTrue();
                assertThat(factors.get(0).get("name").asString()).isNotBlank();
                assertThat(factors.get(1).get("overLimit").asBoolean()).isFalse();
                assertThat(factors.get(1).get("flag").asString()).isEqualTo("D");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        // 关键字按 MN 也能搜到
        assertThat(call(HttpMethod.GET, "/api/v1/data/latest?keyword=" + d.mn().substring(0, 10), admin, null, 200)
                .get("data")).hasSize(1);

        // 别的组织的受限用户：最新值列表里没有、按数采仪查 403
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "外" + s, "parentId", 1),
                200));
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "data" + s,
                "name", "数据" + s, "permissions", List.of("monitor:view", "data:view", "data:export")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "d" + s, "displayName", "d",
                "password", "Passw0rd1", "orgId", org, "roleIds", List.of(role)), 200);
        String user = login("d" + s, "Passw0rd1");
        assertThat(call(HttpMethod.GET, "/api/v1/data/latest?keyword=" + s, user, null, 200).get("data")).isEmpty();
        String range = "&begin=" + q(t.minusSeconds(60)) + "&end=" + q(t.plusSeconds(60));
        call(HttpMethod.GET, "/api/v1/data/rtd?dauId=" + d.dauId() + range, user, null, 403);
        call(HttpMethod.GET, "/api/v1/data/rtd?siteId=" + siteId + range, user, null, 403);
        call(HttpMethod.GET, "/api/v1/data/export?period=RTD&siteIds=" + siteId + range, user, null, 403);
        call(HttpMethod.GET, "/api/v1/site-info?dauId=" + d.dauId(), user, null, 403);
    }

    @Test
    void seriesTablesAndRevisionsAcrossMonths() throws Exception {
        long siteId = site(1, "曲线" + s);
        DeviceRef d = dau(siteId, "B", "2017", false);
        Instant base = Instant.parse("2026-05-31T22:00:00Z");
        for (int i = 0; i < 4; i++) {
            Instant t = base.plus(Duration.ofHours(i));
            bus.publish(new HubEvent.StatReported(d, "2017", "2061", HubEvent.Period.HOUR, t, false, false, null,
                    DataIngestTest.values("w01018", Map.of("Avg", String.valueOf(10 + i), "Min", "1", "Max", "30",
                            "Flag", "N"), "w21003", Map.of("Avg", "0.5", "Flag", "N")), Instant.now()));
            bus.publish(new HubEvent.RtdReported(d, "2017", t, i == 3, DataIngestTest.values("w01018",
                    Map.of("Rtd", String.valueOf(20 + i), "ZsRtd", "1", "Flag", "N")), Instant.now()));
        }
        // 第一个小时补采覆盖一次
        bus.publish(new HubEvent.StatReported(d, "2017", "2061", HubEvent.Period.HOUR, base, false, true, 99L,
                DataIngestTest.values("w01018", Map.of("Avg", "11.5", "Flag", "N")), Instant.now()));
        Instant end = base.plus(Duration.ofHours(4));
        String range = "&begin=" + q(base) + "&end=" + q(end);
        eventually(() -> assertThat(jdbc.queryForObject("select count(*) from eh_stat_revision where dau_id = ?",
                Long.class, d.dauId())).isEqualTo(1));

        JsonNode series = call(HttpMethod.GET, "/api/v1/data/series?siteId=" + siteId
                + "&factorCode=w01018&period=HOUR" + range, admin, null, 200).get("data");
        assertThat(series.get("points")).hasSize(4);
        assertThat(series.at("/points/0/v").decimalValue()).isEqualByComparingTo("11.5");
        assertThat(series.get("downsampled").asBoolean()).isFalse();
        JsonNode rtdSeries = call(HttpMethod.GET, "/api/v1/data/series?siteId=" + siteId
                + "&factorCode=w01018&period=rtd&zs=true" + range, admin, null, 200).get("data");
        assertThat(rtdSeries.get("points")).hasSize(4);
        assertThat(rtdSeries.at("/points/3/refill").asBoolean()).isTrue();
        assertThat(rtdSeries.at("/points/0/v").decimalValue()).isEqualByComparingTo("1");
        // 实时曲线最多 7 天
        call(HttpMethod.GET, "/api/v1/data/series?siteId=" + siteId + "&factorCode=w01018&period=RTD&begin="
                + q(base) + "&end=" + q(base.plus(Duration.ofDays(8))), admin, null, 400);

        // 实时数据表：5 月、6 月两张表，每页 3 条跨表
        JsonNode page1 = call(HttpMethod.GET, "/api/v1/data/rtd?siteId=" + siteId + range + "&size=3", admin, null,
                200).get("data");
        assertThat(page1.get("total").asLong()).isEqualTo(4);
        assertThat(page1.get("items")).hasSize(3);
        assertThat(page1.at("/items/0/dataTime").asString()).isEqualTo("2026-06-01T01:00:00Z");
        JsonNode page2 = call(HttpMethod.GET, "/api/v1/data/rtd?siteId=" + siteId + range + "&size=3&page=2", admin,
                null, 200).get("data");
        assertThat(page2.get("items")).hasSize(1);
        assertThat(page2.at("/items/0/dataTime").asString()).isEqualTo("2026-05-31T22:00:00Z");
        assertThat(page2.at("/items/0/values/w01018/Rtd").asString()).isEqualTo("20");

        // 小时宽表：一个时间点一行，修改次数和来源
        JsonNode hours = call(HttpMethod.GET, "/api/v1/data/hour?dauId=" + d.dauId() + range, admin, null, 200)
                .get("data");
        assertThat(hours.get("total").asLong()).isEqualTo(4);
        JsonNode first = hours.get("items").get(3);
        assertThat(first.get("dataTime").asString()).isEqualTo(q(base));
        assertThat(first.at("/factors/w01018/avg").decimalValue()).isEqualByComparingTo("11.5");
        assertThat(first.at("/factors/w01018/revisionCount").asInt()).isEqualTo(1);
        assertThat(first.at("/factors/w01018/source").asString()).isEqualTo("FETCH");
        assertThat(first.at("/factors/w21003/avg").decimalValue()).isEqualByComparingTo("0.5");
        JsonNode filtered = call(HttpMethod.GET, "/api/v1/data/hour?siteId=" + siteId + "&factorCodes=w21003"
                + range, admin, null, 200).get("data");
        assertThat(filtered.at("/items/0/factors").has("w01018")).isFalse();
        call(HttpMethod.GET, "/api/v1/data/hour" + "?begin=" + q(base) + "&end=" + q(end), admin, null, 400);

        JsonNode revisions = call(HttpMethod.GET, "/api/v1/data/revisions?dauId=" + d.dauId()
                + "&factorCode=w01018&period=HOUR&dataTime=" + q(base), admin, null, 200).get("data");
        assertThat(revisions).hasSize(1);
        assertThat(revisions.at("/0/avg").decimalValue()).isEqualByComparingTo("10");
        assertThat(revisions.at("/0/source").asString()).isEqualTo("UPLOAD");
        assertThat(revisions.at("/0/newSource").asString()).isEqualTo("FETCH");
        assertThat(revisions.at("/0/newCommandId").asString()).isEqualTo("99");

        // 导出：CSV，一个时间点一行
        String csv = download("/api/v1/data/export?period=HOUR&siteIds=" + siteId + "&factorCodes=w01018" + range);
        String[] lines = csv.split("\r\n");
        assertThat(lines).hasSize(5);
        assertThat(lines[0]).contains("w01018");
        assertThat(lines[1]).contains(d.mn()).contains("11.5");
        String xlsx = download("/api/v1/data/export?period=RTD&format=xlsx&siteIds=" + siteId + range);
        assertThat(xlsx).startsWith("PK");
    }

    @Test
    void exportLimitAndOtherDataAndSiteInfoByVersion() throws Exception {
        long siteId = site(1, "导出" + s);
        DeviceRef v2017 = dau(siteId, "C", "2017", false);
        DeviceRef v2025 = dau(siteId, "D", "2025", false);
        // 超过 10 万行：400，不写文件
        Instant base = Instant.parse("2026-07-01T00:00:00Z");
        String table = tables.ensure(DataTables.Kind.RTD, base);
        String at = "TIMESTAMP '" + LocalDateTime.ofInstant(base, ZoneOffset.UTC).toString().replace('T', ' ') + "'";
        jdbc.update("insert into " + table + " (id, dau_id, site_id, data_time, received_at, refill, data_json) "
                + "select " + (9_000_000_000L + Long.parseLong(s) * 1_000_000L) + " + x, " + v2017.dauId() + ", "
                + siteId + ", dateadd('SECOND', x, " + at + "), " + at + ", false, '{}' from system_range(1, 100001)");
        call(HttpMethod.GET, "/api/v1/data/export?period=RTD&siteIds=" + siteId + "&begin=" + q(base) + "&end="
                + q(base.plus(Duration.ofDays(5))), admin, null, 400);

        // 同一个 i13005：2017 是消解时长，2025 是消解温度设定值（按数采仪版本解释）
        Instant t = Instant.parse("2026-07-02T00:00:00Z");
        bus.publish(new HubEvent.SiteInfoReported(v2017, "2017", "3020", t, DataIngestTest.values("w01018",
                Map.of("i13005", "30")), Instant.now()));
        bus.publish(new HubEvent.SiteInfoReported(v2025, "2025", "3020", t, DataIngestTest.values("w01018",
                Map.of("i13005", "165")), Instant.now()));
        bus.publish(new HubEvent.OtherDataReported(v2017, "2017", "2021", t, false, DataIngestTest.values("SB1",
                Map.of("RS", "1")), Instant.now()));
        eventually(() -> assertThat(jdbc.queryForObject("select count(*) from eh_site_info where dau_id in (?, ?)",
                Long.class, v2017.dauId(), v2025.dauId())).isEqualTo(2));
        String n2017 = call(HttpMethod.GET, "/api/v1/site-info?dauId=" + v2017.dauId() + "&type=PARAM", admin, null,
                200).at("/data/items/0/infoName").asString();
        String n2025 = call(HttpMethod.GET, "/api/v1/site-info?dauId=" + v2025.dauId() + "&type=param", admin, null,
                200).at("/data/items/0/infoName").asString();
        assertThat(n2017).isNotBlank().isNotEqualTo(n2025);
        assertThat(n2025).isNotBlank();
        eventually(() -> {
            try {
                JsonNode other = call(HttpMethod.GET, "/api/v1/data/other/2021?dauId=" + v2017.dauId() + "&begin="
                        + q(t.minusSeconds(1)) + "&end=" + q(t.plusSeconds(1)), admin, null, 200).get("data");
                assertThat(other.get("total").asLong()).isEqualTo(1);
                assertThat(other.at("/items/0/values/SB1/RS").asString()).isEqualTo("1");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
    }

    @Test
    void downsampleKeepsExtremes() {
        Instant b = Instant.parse("2026-01-01T00:00:00Z");
        List<DataQueryService.SeriesPoint> points = new ArrayList<>();
        for (int i = 0; i < 5000; i++) {
            BigDecimal v = BigDecimal.valueOf(i == 1234 ? 999 : i % 10);
            points.add(new DataQueryService.SeriesPoint(b.plusSeconds(i), v, null, null, "N", i == 4999));
        }
        Instant e = b.plusSeconds(4999);
        List<DataQueryService.SeriesPoint> out = DataQueryService.downsample(points, b, e, 2000);
        assertThat(out.size()).isLessThanOrEqualTo(2000).isGreaterThan(1000);
        assertThat(out.stream().map(DataQueryService.SeriesPoint::max).max(BigDecimal::compareTo).orElseThrow())
                .isEqualByComparingTo("999");
        assertThat(out.getLast().refill()).isTrue();
        assertThat(out.getLast().t()).isEqualTo(e);
    }

    private String download(String url) throws Exception {
        MvcResult r = mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(r.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION)).contains("attachment");
        byte[] body = r.getResponse().getContentAsByteArray();
        String text = new String(body, StandardCharsets.UTF_8);
        return text.startsWith("﻿") ? text.substring(1) : text;
    }
}
