package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 按时间段查询、导出的上限：时间要在合法区间内，跨度按周期有上限；分表遍历不会因为离谱的时间段卡住。
 */
class QueryLimitTest extends IntegrationTestSupport {

    @Autowired
    DataTables tables;

    String admin;
    long siteId;
    long dauId;

    @BeforeEach
    void setUp() throws Exception {
        admin = admin();
        String s = suffix();
        siteId = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "上限" + s,
                "siteType", "WASTEWATER"), 200));
        dauId = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId,
                "mn", ("QL" + s + "000000000000000000000000").substring(0, 24), "protocolVersion", "2017"), 200));
    }

    private static String range(Instant begin, Instant end) {
        return "&begin=" + begin + "&end=" + end;
    }

    @Test
    void extremeRangesAreRejectedQuickly() throws Exception {
        String extreme = "&begin=-9223372036854775808&end=9223372036854775807";
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            call(HttpMethod.GET, "/api/v1/data/rtd?siteId=" + siteId + extreme, admin, null, 400);
            call(HttpMethod.GET, "/api/v1/data/minute?siteId=" + siteId + extreme, admin, null, 400);
            call(HttpMethod.GET, "/api/v1/data/day?siteId=" + siteId
                    + "&begin=-999999999-01-01T00:00:00Z&end=2026-01-01T00:00:00Z", admin, null, 400);
            call(HttpMethod.GET, "/api/v1/data/export?period=RTD&siteIds=" + siteId + extreme, admin, null, 400);
            call(HttpMethod.GET, "/api/v1/data/other/2013?dauId=" + dauId + extreme, admin, null, 400);
        });
    }

    @Test
    void spanLimitDependsOnPeriod() throws Exception {
        Instant end = Instant.parse("2026-06-30T00:00:00Z");
        call(HttpMethod.GET, "/api/v1/data/rtd?siteId=" + siteId + range(end.minus(Duration.ofDays(31)), end),
                admin, null, 200);
        call(HttpMethod.GET, "/api/v1/data/rtd?siteId=" + siteId + range(end.minus(Duration.ofDays(32)), end),
                admin, null, 400);
        call(HttpMethod.GET, "/api/v1/data/minute?siteId=" + siteId + range(end.minus(Duration.ofDays(93)), end),
                admin, null, 200);
        call(HttpMethod.GET, "/api/v1/data/minute?siteId=" + siteId + range(end.minus(Duration.ofDays(94)), end),
                admin, null, 400);
        call(HttpMethod.GET, "/api/v1/data/hour?siteId=" + siteId + range(end.minus(Duration.ofDays(1000)), end),
                admin, null, 200);
        call(HttpMethod.GET, "/api/v1/data/hour?siteId=" + siteId + range(end.minus(Duration.ofDays(2000)), end),
                admin, null, 400);
        call(HttpMethod.GET, "/api/v1/data/day?siteId=" + siteId + range(end.minus(Duration.ofDays(3000)), end),
                admin, null, 200);
        call(HttpMethod.GET, "/api/v1/data/export?period=RTD&siteIds=" + siteId
                + range(end.minus(Duration.ofDays(40)), end), admin, null, 400);
        assertThat(mvc.perform(get("/api/v1/data/export?period=MINUTE&siteIds=" + siteId
                        + range(end.minus(Duration.ofDays(40)), end)).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        call(HttpMethod.GET, "/api/v1/data/other/2013?dauId=" + dauId + range(end.minus(Duration.ofDays(400)), end),
                admin, null, 400);
    }

    @Test
    void exportSiteCountIsLimited() throws Exception {
        StringBuilder ids = new StringBuilder(String.valueOf(siteId));
        for (int i = 0; i < 600; i++) {
            ids.append(',').append(siteId + 1000 + i);
        }
        Instant end = Instant.parse("2026-06-30T00:00:00Z");
        call(HttpMethod.GET, "/api/v1/data/export?period=HOUR&siteIds=" + ids
                + range(end.minus(Duration.ofDays(1)), end), admin, null, 400);
    }

    @Test
    void tableWalkStaysInsideTheValidRange() {
        List<String> found = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> tables.tablesBetween(
                DataTables.Kind.RTD, Instant.ofEpochMilli(Long.MIN_VALUE), Instant.ofEpochMilli(Long.MAX_VALUE)));
        assertThat(found).allMatch(t -> t.startsWith("eh_rtd_20"));
        assertThat(tables.tablesBetween(DataTables.Kind.MINUTE, Instant.parse("1900-01-01T00:00:00Z"),
                Instant.parse("1999-12-31T00:00:00Z"))).isEmpty();
        assertThat(tables.tablesBetween(DataTables.Kind.HOUR, Instant.parse("2200-01-01T00:00:00Z"),
                Instant.parse("2300-01-01T00:00:00Z"))).isEmpty();
    }
}
