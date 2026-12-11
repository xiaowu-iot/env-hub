package io.github.xiaowuiot.env.platform.backfill;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.lease.Leases;
import io.github.xiaowuiot.env.platform.validity.ValidityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * 补采的上限：超大时间段先估算再切块；自动补采超上限时从近到远截断；离线设备的排队任务不堵别的设备；排队太久的过期。
 */
class BackfillLimitTest extends IntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    BackfillService service;
    @Autowired
    ValidityService validity;
    @Autowired
    BackfillProperties props;

    String admin;
    String s;
    long siteId;

    @BeforeEach
    void setUp() throws Exception {
        admin = admin();
        s = suffix();
        siteId = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "补采上限" + s,
                "siteType", "WASTEWATER"), 200));
    }

    private long dau(String tail, boolean online) throws Exception {
        String mn = ("BL" + s + tail + "000000000000000000000000").substring(0, 24);
        long id = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", "2017"), 200));
        jdbc.update("insert into eh_device_state (dau_id, online, connection_count, encrypted, key_expiring, "
                + "updated_at) values (?, ?, 0, false, false, ?)", id, online, LocalDateTime.now());
        return id;
    }

    private String mn(long dauId) {
        return jdbc.queryForObject("select mn from eh_dau where id = ?", String.class, dauId);
    }

    private long count(long dauId, String status) {
        return jdbc.queryForObject("select count(*) from eh_backfill_task where dau_id = ? and status = ?",
                Long.class, dauId, status);
    }

    private static Map<String, String> range(String begin, String end) {
        return Map.of("begin", begin, "end", end);
    }

    @Test
    void hugeRequestsAreRejectedBeforeChunking() throws Exception {
        long dauId = dau("A", false);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId, "period", "MINUTE",
                    "ranges", List.of(range("0001-01-01T00:00:00Z", "9999-01-01T00:00:00Z"))), 400);
            // 合法区间内、单段跨度超过上限（分钟数据 31 天）
            call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId, "period", "MINUTE",
                    "ranges", List.of(range("2026-01-01T00:00:00Z", "2026-02-15T00:00:00Z"))), 400);
            // 每段都不超，加起来的块数超过一次 500 个
            call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId, "period", "HOUR",
                    "ranges", List.of(range("2024-01-01T00:00:00Z", "2024-11-30T00:00:00Z"),
                            range("2025-01-01T00:00:00Z", "2025-11-30T00:00:00Z"))), 400);
        });
        List<String> hours = new ArrayList<>();
        Instant h = Instant.parse("2026-01-01T00:00:00Z");
        for (int i = 0; i < 2001; i++) {
            hours.add(h.plus(Duration.ofHours(2L * i)).toString());
        }
        call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId, "period", "HOUR",
                "hours", hours), 400);
        List<Map<String, String>> ranges = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            ranges.add(range(h.plus(Duration.ofDays(i)).toString(), h.plus(Duration.ofDays(i)).toString()));
        }
        call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId, "period", "HOUR",
                "ranges", ranges), 400);
        assertThat(count(dauId, "QUEUED")).isZero();
        assertThat(BackfillPlanner.estimate(BackfillPlanner.Period.MINUTE, List.of(new BackfillPlanner.Range(
                Instant.parse("0001-01-01T00:00:00Z"), Instant.parse("9999-01-01T00:00:00Z")))))
                .isGreaterThan(40_000_000L);
        // 估算和实际切块一致
        List<BackfillPlanner.Range> r = List.of(new BackfillPlanner.Range(h, h.plus(Duration.ofHours(49))),
                new BackfillPlanner.Range(h.plus(Duration.ofDays(5)), h.plus(Duration.ofDays(5))));
        assertThat(BackfillPlanner.estimate(BackfillPlanner.Period.HOUR, r))
                .isEqualTo(BackfillPlanner.chunk(BackfillPlanner.Period.HOUR, r).size());
    }

    @Test
    void autoBackfillTruncatesNewestFirstInsteadOfFailing() throws Exception {
        long dauId = dau("B", false);
        Instant base = clock.instant().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofDays(2));
        // 5 个不相邻的缺数小时，每个一个任务；最新那个已经有排队任务覆盖
        List<Instant> hours = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            hours.add(base.plus(Duration.ofHours(3L * i)));
        }
        call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId, "period", "HOUR",
                "hours", List.of(hours.get(4).toString())), 200);
        int saved = props.getMaxTasksPerRequest();
        props.setMaxTasksPerRequest(3);
        try {
            List<Long> ids = service.createAuto(Map.of(dauId, hours));
            assertThat(ids).hasSize(3);
        } finally {
            props.setMaxTasksPerRequest(saved);
        }
        List<LocalDateTime> auto = jdbc.queryForList("select begin_time from eh_backfill_task where dau_id = ? "
                + "and source = 'AUTO' order by begin_time", LocalDateTime.class, dauId);
        // 覆盖了的不算数，剩下 4 个里取最近的 3 个
        assertThat(auto).containsExactly(DbTimes.toDb(hours.get(1)), DbTimes.toDb(hours.get(2)),
                DbTimes.toDb(hours.get(3)));
    }

    @Test
    void offlineDevicesDoNotBlockTheQueueAndStaleTasksExpire() throws Exception {
        long offline = dau("C", false);
        long online = dau("D", true);
        Instant now = clock.instant();
        // 离线设备攒了 600 个更早的排队任务
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            rows.add(new Object[]{Ids.next(), offline, siteId, DbTimes.toDb(now.minus(Duration.ofDays(1))),
                    DbTimes.toDb(now.minus(Duration.ofDays(2)).plusMillis(i))});
        }
        jdbc.batchUpdate("insert into eh_backfill_task (id, dau_id, site_id, period, begin_time, end_time, status, "
                + "attempts, data_count, source, created_by, created_at) values (?, ?, ?, 'HOUR', ?, ?, 'QUEUED', 0, "
                + "0, 'AUTO', 'system', ?)", rows.stream().map(r -> new Object[]{r[0], r[1], r[2], r[3], r[3], r[4]})
                .toList());
        Instant h = now.truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(5));
        long task = createdTask(online, h);

        BackfillTest.FakeGateway gateway = new BackfillTest.FakeGateway();
        // 半点，不在整点回避时段
        Clock clock = Clock.fixed(now.truncatedTo(ChronoUnit.HOURS).plus(Duration.ofMinutes(30)), ZoneOffset.UTC);
        try (BackfillScheduler scheduler = new BackfillScheduler(jdbc, () -> gateway, validity, service, props,
                ProtocolZone.BEIJING, ZoneId.of("Asia/Shanghai"), clock, Leases.alwaysHeld())) {
            scheduler.dispatch();
            assertThat(gateway.calls).anyMatch(c -> c.mn().equals(mn(online)));
            assertThat(gateway.calls).noneMatch(c -> c.mn().equals(mn(offline)));
            assertThat(jdbc.queryForObject("select status from eh_backfill_task where id = ?", String.class, task))
                    .isEqualTo("RUNNING");
            assertThat(count(offline, "QUEUED")).isEqualTo(600);

            // 排队超过 7 天的标成过期，可以重试
            long stale = Ids.next();
            jdbc.update("insert into eh_backfill_task (id, dau_id, site_id, period, begin_time, end_time, status, "
                    + "attempts, data_count, source, created_by, created_at) values (?, ?, ?, 'HOUR', ?, ?, "
                    + "'QUEUED', 0, 0, 'MANUAL', 'x', ?)", stale, offline, siteId, DbTimes.toDb(h),
                    DbTimes.toDb(h), DbTimes.toDb(clock.instant().minus(Duration.ofDays(8))));
            assertThat(scheduler.expire()).isGreaterThanOrEqualTo(1);
            assertThat(jdbc.queryForObject("select status from eh_backfill_task where id = ?", String.class, stale))
                    .isEqualTo("EXPIRED");
            assertThat(count(offline, "QUEUED")).isEqualTo(600);
            call(HttpMethod.POST, "/api/v1/backfill/tasks/" + stale + "/retry", admin, null, 200);
            assertThat(jdbc.queryForObject("select status from eh_backfill_task where id = ?", String.class, stale))
                    .isEqualTo("QUEUED");
        } finally {
            // 别的测试类共用这个库：不留在线设备的排队 / 进行中任务
            jdbc.update("update eh_device_state set online = false where dau_id = ?", online);
            jdbc.update("update eh_backfill_task set status = 'CANCELLED' where dau_id in (?, ?) "
                    + "and status in ('QUEUED', 'RUNNING')", online, offline);
        }
    }

    private long createdTask(long dauId, Instant hour) throws Exception {
        JsonNodeIds ids = new JsonNodeIds(call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId,
                "period", "HOUR", "hours", List.of(hour.toString())), 200));
        return ids.first();
    }

    private record JsonNodeIds(tools.jackson.databind.JsonNode res) {
        long first() {
            return Long.parseLong(res.get("data").get(0).asString());
        }
    }
}
