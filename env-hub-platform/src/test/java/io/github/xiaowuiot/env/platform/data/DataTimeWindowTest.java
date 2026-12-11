package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 数据时间不合理（现场机时钟跑到未来、复位到很早）：不入库、不建分表，也不会把最新值钉在未来那一条上。
 */
class DataTimeWindowTest extends IntegrationTestSupport {

    @Autowired
    EventBus bus;
    @Autowired
    DataTables tables;
    @Autowired
    LatestValues latest;
    @Autowired
    DataIngestor ingestor;

    private DeviceRef dau() throws Exception {
        String admin = admin();
        String s = suffix();
        long siteId = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "时钟" + s,
                "siteType", "WASTEWATER"), 200));
        String mn = ("DT" + s + "000000000000000000000000").substring(0, 24);
        long id = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", "2017"), 200));
        return new DeviceRef(mn, id, siteId, "时钟" + s, 1L);
    }

    private static Map<String, Map<String, String>> rtd(String value) {
        return Map.of("w01018", Map.of("Rtd", value, "Flag", "N"));
    }

    @Test
    void futureDataDoesNotPinLatestValuesOrCreateTables() throws Exception {
        DeviceRef d = dau();
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        Instant future = now.plus(Duration.ofDays(3650));
        Instant ancient = Instant.parse("2001-03-01T00:00:00Z");
        long rejectedBefore = tables.rejected();

        bus.publish(new HubEvent.RtdReported(d, "2017", future, false, rtd("99"), Instant.now()));
        bus.publish(new HubEvent.RtdReported(d, "2017", ancient, false, rtd("88"), Instant.now()));
        bus.publish(new HubEvent.StatReported(d, "2017", "2061", HubEvent.Period.HOUR, future, false, false, null,
                Map.of("w01018", Map.of("Avg", "5", "Flag", "N")), Instant.now()));
        bus.publish(new HubEvent.RtdReported(d, "2017", now.minus(Duration.ofMinutes(1)), false, rtd("1.5"),
                Instant.now()));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(ingestor.pending()).isZero();
            LatestValues.Snapshot s = latest.rtd(d.dauId());
            assertThat(s).isNotNull();
            assertThat(s.values().get("w01018").get("Rtd")).isEqualTo("1.5");
            assertThat(tables.rejected() - rejectedBefore).isGreaterThanOrEqualTo(3);
        });
        assertThat(tables.list(DataTables.Kind.RTD)).doesNotContain(DataTables.name(DataTables.Kind.RTD, future),
                DataTables.name(DataTables.Kind.RTD, ancient));
        assertThat(tables.list(DataTables.Kind.HOUR)).doesNotContain(DataTables.name(DataTables.Kind.HOUR, future));
        // 稍晚于现在（时钟偏差几分钟）的照收
        bus.publish(new HubEvent.RtdReported(d, "2017", now.plus(Duration.ofMinutes(5)), false, rtd("2.5"),
                Instant.now()));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(latest.rtd(d.dauId()).values().get("w01018").get("Rtd")).isEqualTo("2.5"));
    }

    @Test
    void windowFollowsTheClock() {
        Instant now = clock.instant();
        assertThat(tables.accepts(now)).isTrue();
        assertThat(tables.accepts(now.plus(Duration.ofDays(20)))).isTrue();
        assertThat(tables.accepts(now.plus(Duration.ofDays(40)))).isFalse();
        assertThat(tables.accepts(now.minus(Duration.ofDays(4 * 366)))).isTrue();
        assertThat(tables.accepts(now.minus(Duration.ofDays(6 * 366)))).isFalse();
        assertThat(tables.ensure(DataTables.Kind.MINUTE, now.plus(Duration.ofDays(400)))).isNull();
        // 不带窗口的（其他模块自己 new 的）只挡 2000 ~ 2100 之外
        DataTables unbounded = new DataTables(jdbc);
        assertThat(unbounded.accepts(now.plus(Duration.ofDays(400)))).isTrue();
        assertThat(unbounded.accepts(Instant.parse("1999-12-31T00:00:00Z"))).isFalse();
    }

    @Autowired
    JdbcTemplate jdbc;
}
