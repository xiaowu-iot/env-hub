package io.github.xiaowuiot.env.platform.backfill;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.lease.Leases;
import io.github.xiaowuiot.env.platform.validity.ValidityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 补采：切块、合并、去重、避峰、按数采仪串行、超时重试、取消和重试、数据范围、回包归属。
 */
class BackfillTest extends IntegrationTestSupport {

    static final ZoneId GMT8 = ZoneId.of("Asia/Shanghai");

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

    @BeforeEach
    void setUp() throws Exception {
        admin = admin();
        s = suffix();
    }

    // ---------------- 时段整理 ----------------

    @Test
    void plannerMergesChunksAndAvoidsTheHour() {
        Instant h = Instant.parse("2026-03-01T00:00:00Z");
        List<Instant> hours = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            hours.add(h.plus(Duration.ofHours(i)));
        }
        hours.add(h.plus(Duration.ofHours(40)));
        hours.add(h.plus(Duration.ofHours(2)));
        var p = BackfillPlanner.Period.HOUR;
        List<BackfillPlanner.Range> merged = BackfillPlanner.merge(p, BackfillPlanner.fromHours(p, hours, GMT8));
        assertThat(merged).containsExactly(new BackfillPlanner.Range(h, h.plus(Duration.ofHours(29))),
                new BackfillPlanner.Range(h.plus(Duration.ofHours(40)), h.plus(Duration.ofHours(40))));
        // 小时数据每条命令最多 24 小时
        assertThat(BackfillPlanner.chunk(p, merged)).containsExactly(
                new BackfillPlanner.Range(h, h.plus(Duration.ofHours(23))),
                new BackfillPlanner.Range(h.plus(Duration.ofHours(24)), h.plus(Duration.ofHours(29))),
                new BackfillPlanner.Range(h.plus(Duration.ofHours(40)), h.plus(Duration.ofHours(40))));
        // 分钟数据：3 个小时 = 180 分钟，每条命令最多 2 小时
        var m = BackfillPlanner.Period.MINUTE;
        List<BackfillPlanner.Range> minutes = BackfillPlanner.chunk(m, BackfillPlanner.merge(m,
                BackfillPlanner.fromHours(m, hours.subList(0, 3), GMT8)));
        assertThat(minutes).containsExactly(
                new BackfillPlanner.Range(h, h.plus(Duration.ofMinutes(119))),
                new BackfillPlanner.Range(h.plus(Duration.ofMinutes(120)), h.plus(Duration.ofMinutes(179))));
        // 日数据：按北京时间的天，同一天的几个小时合成一天
        var d = BackfillPlanner.Period.DAY;
        Instant day = Instant.parse("2026-02-28T16:00:00Z");
        assertThat(BackfillPlanner.merge(d, BackfillPlanner.fromHours(d, hours.subList(0, 5), GMT8)))
                .containsExactly(new BackfillPlanner.Range(day, day));
        List<BackfillPlanner.Range> days = BackfillPlanner.chunk(d, BackfillPlanner.align(d, List.of(
                new BackfillPlanner.Range(day, day.plus(Duration.ofDays(40)))), GMT8));
        assertThat(days).hasSize(2);
        assertThat(days.getFirst().end()).isEqualTo(day.plus(Duration.ofDays(30)));

        assertThat(BackfillPlanner.avoid("58-5", LocalTime.of(10, 59))).isTrue();
        assertThat(BackfillPlanner.avoid("58-5", LocalTime.of(11, 3))).isTrue();
        assertThat(BackfillPlanner.avoid("58-5", LocalTime.of(11, 6))).isFalse();
        assertThat(BackfillPlanner.avoid("0-5", LocalTime.of(11, 30))).isFalse();
        assertThat(BackfillPlanner.avoid("", LocalTime.of(11, 0))).isFalse();
    }

    // ---------------- 接口 ----------------

    private long site(long orgId) throws Exception {
        return createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", orgId, "name", "补采" + s
                + orgId, "siteType", "WASTEWATER"), 200));
    }

    private long dau(long siteId, String tail, boolean online) throws Exception {
        String mn = ("BF" + s + tail + "000000000000000000000000").substring(0, 24);
        long id = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", "2017"), 200));
        jdbc.update("insert into eh_device_state (dau_id, online, connection_count, encrypted, key_expiring, "
                + "updated_at) values (?, ?, 0, false, false, ?)", id, online, LocalDateTime.now());
        return id;
    }

    private List<Long> ids(JsonNode res) {
        List<Long> out = new ArrayList<>();
        res.get("data").forEach(n -> out.add(Long.parseLong(n.asString())));
        return out;
    }

    private String status(long taskId) {
        return jdbc.queryForObject("select status from eh_backfill_task where id = ?", String.class, taskId);
    }

    @Test
    void createDeduplicatesAndRespectsScope() throws Exception {
        long siteId = site(1);
        long dauId = dau(siteId, "A", false);
        Instant h = Instant.parse("2026-04-01T00:00:00Z");
        List<String> hours = List.of(h.toString(), h.plus(Duration.ofHours(1)).toString(),
                h.plus(Duration.ofHours(5)).toString());
        List<Long> created = ids(call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId,
                "period", "HOUR", "hours", hours), 200));
        assertThat(created).hasSize(2);
        // 同一时段已经在排队：跳过
        assertThat(ids(call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("siteId", siteId, "period", "hour",
                "hours", hours.subList(0, 1)), 200))).isEmpty();
        // 时间段：两天的小时数据切成两个任务
        assertThat(ids(call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId, "period", "HOUR",
                "ranges", List.of(Map.of("begin", "2026-04-10T00:00:00Z", "end", "2026-04-11T23:00:00Z"))), 200)))
                .hasSize(2);
        call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId, "period", "HOUR"), 400);
        call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", dauId, "period", "WEEK",
                "hours", hours), 400);

        JsonNode list = call(HttpMethod.GET, "/api/v1/backfill/tasks?dauId=" + dauId, admin, null, 200).get("data");
        assertThat(list.get("total").asLong()).isEqualTo(4);
        assertThat(list.at("/items/0/status").asString()).isEqualTo("QUEUED");
        assertThat(list.at("/items/0/mn").asString()).startsWith("BF" + s);

        long first = created.getFirst();
        call(HttpMethod.POST, "/api/v1/backfill/tasks/" + first + "/retry", admin, null, 409);
        call(HttpMethod.POST, "/api/v1/backfill/tasks/" + first + "/cancel", admin, null, 200);
        assertThat(status(first)).isEqualTo("CANCELLED");
        call(HttpMethod.POST, "/api/v1/backfill/tasks/" + first + "/cancel", admin, null, 409);
        call(HttpMethod.POST, "/api/v1/backfill/tasks/" + first + "/retry", admin, null, 200);
        assertThat(status(first)).isEqualTo("QUEUED");

        // 别的组织的受限用户：看不到、建不了、取消不了
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "补" + s, "parentId", 1),
                200));
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "bf" + s,
                "name", "补采" + s, "permissions", List.of("backfill:manage", "validity:view")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "b" + s, "displayName", "b",
                "password", "Passw0rd1", "orgId", org, "roleIds", List.of(role)), 200);
        String user = login("b" + s, "Passw0rd1");
        call(HttpMethod.POST, "/api/v1/backfill", user, Map.of("dauId", dauId, "period", "HOUR", "hours", hours), 403);
        call(HttpMethod.POST, "/api/v1/backfill", user, Map.of("siteId", siteId, "period", "HOUR", "hours", hours),
                403);
        call(HttpMethod.POST, "/api/v1/backfill/tasks/" + first + "/cancel", user, null, 403);
        assertThat(call(HttpMethod.GET, "/api/v1/backfill/tasks", user, null, 200).at("/data/total").asLong())
                .isZero();
        call(HttpMethod.GET, "/api/v1/backfill/tasks?dauId=" + dauId, user, null, 403);
    }

    // ---------------- 下发 ----------------

    /** 记下下发的命令，结果由测试控制。 */
    static final class FakeGateway implements CommandGateway {
        record Call(String mn, String cn, Map<String, String> params, Origin origin, long id,
                    CompletableFuture<CommandResult> result) {
        }

        final List<Call> calls = new CopyOnWriteArrayList<>();
        long next = 1000;

        @Override
        public Submitted submit(String mn, String cn, Map<String, String> params, Duration timeout, Origin origin) {
            CompletableFuture<CommandResult> f = new CompletableFuture<>();
            Call c = new Call(mn, cn, params, origin, ++next, f);
            calls.add(c);
            return new Submitted(c.id(), f);
        }

        void complete(int index, String status, int packets) {
            Call c = calls.get(index);
            List<Map<String, String>> data = new ArrayList<>();
            for (int i = 0; i < packets; i++) {
                data.add(Map.of("DataTime", "x"));
            }
            c.result().complete(new CommandResult(c.id(), "qn", status, 1, null, data));
        }

        @Override
        public Submitted rotateKey(String mn, Origin origin) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ActivationCandidate> pendingActivations() {
            return List.of();
        }

        @Override
        public Submitted activate(ActivationOrder order, Origin origin) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void dispatchIsSerialAvoidsTheHourAndRetriesTimeouts() throws Exception {
        long siteId = site(1);
        long online = dau(siteId, "B", true);
        long offline = dau(siteId, "C", false);
        Instant h = Instant.parse("2026-05-01T00:00:00Z");
        List<Long> tasks = ids(call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", online,
                "period", "HOUR", "hours", List.of(h.toString(), h.plus(Duration.ofHours(30)).toString())), 200));
        List<Long> offlineTasks = ids(call(HttpMethod.POST, "/api/v1/backfill", admin, Map.of("dauId", offline,
                "period", "HOUR", "hours", List.of(h.toString())), 200));
        assertThat(tasks).hasSize(2);

        FakeGateway gateway = new FakeGateway();
        // 北京时间 12:59：整点前不发
        Clock beforeHour = Clock.fixed(Instant.parse("2026-05-02T04:59:00Z"), ZoneOffset.UTC);
        try (BackfillScheduler early = new BackfillScheduler(jdbc, () -> gateway, validity, service, props,
                ProtocolZone.BEIJING, GMT8, beforeHour, Leases.alwaysHeld())) {
            assertThat(early.dispatch()).isZero();
        }
        Clock clock = Clock.fixed(Instant.parse("2026-05-02T04:30:00Z"), ZoneOffset.UTC);
        try (BackfillScheduler scheduler = new BackfillScheduler(jdbc, () -> gateway, validity, service, props,
                ProtocolZone.BEIJING, GMT8, clock, Leases.alwaysHeld())) {
            assertThat(scheduler.dispatch()).isEqualTo(1);
            FakeGateway.Call first = gateway.calls.getFirst();
            assertThat(first.cn()).isEqualTo("2061");
            // 北京时间
            assertThat(first.params()).containsEntry("BeginTime", "20260501080000")
                    .containsEntry("EndTime", "20260501080000");
            assertThat(first.origin().source()).isEqualTo(CommandGateway.Source.WEB);
            assertThat(status(tasks.getFirst())).isEqualTo("RUNNING");
            // 回包归属：同数采仪、周期一致、时间落在任务时段内
            assertThat(scheduler.attribute(online, HubEvent.Period.HOUR, h)).isEqualTo(first.id());
            assertThat(scheduler.attribute(online, HubEvent.Period.MINUTE, h)).isNull();
            assertThat(scheduler.attribute(online, HubEvent.Period.HOUR, h.plus(Duration.ofHours(2)))).isNull();

            // 同一台同时只跑一个；不在线的不发
            assertThat(scheduler.dispatch()).isZero();
            assertThat(gateway.calls).hasSize(1);
            assertThat(status(offlineTasks.getFirst())).isEqualTo("QUEUED");

            // 超时：第一次重新排队，第二次（达到 2 次上限）记超时
            gateway.complete(0, "TIMEOUT", 0);
            await().atMost(Duration.ofSeconds(5)).until(() -> "QUEUED".equals(status(tasks.getFirst())));
            assertThat(scheduler.dispatch()).isEqualTo(1);
            assertThat(gateway.calls.get(1).params().get("BeginTime")).isEqualTo("20260501080000");
            gateway.complete(1, "TIMEOUT", 0);
            await().atMost(Duration.ofSeconds(5)).until(() -> "TIMEOUT".equals(status(tasks.getFirst())));
            assertThat(jdbc.queryForObject("select attempts from eh_backfill_task where id = ?", Integer.class,
                    tasks.getFirst())).isEqualTo(2);

            // 下一个任务：成功，记回包条数和命令 ID
            assertThat(scheduler.dispatch()).isEqualTo(1);
            gateway.complete(2, "SUCCESS", 3);
            await().atMost(Duration.ofSeconds(5)).until(() -> "SUCCESS".equals(status(tasks.get(1))));
            // 9012 往往比回包先入库：任务结束后晚到的回包也认得出来
            assertThat(scheduler.attribute(online, HubEvent.Period.HOUR, h.plus(Duration.ofHours(30))))
                    .isEqualTo(gateway.calls.get(2).id());
            Map<String, Object> done = jdbc.queryForMap("select * from eh_backfill_task where id = ?", tasks.get(1));
            assertThat(((Number) done.get("data_count")).intValue()).isEqualTo(3);
            assertThat(((Number) done.get("command_id")).longValue()).isEqualTo(gateway.calls.get(2).id());
            assertThat(done.get("finished_at")).isNotNull();

            // 没有数据、执行失败
            call(HttpMethod.POST, "/api/v1/backfill/tasks/" + tasks.getFirst() + "/retry", admin, null, 200);
            assertThat(scheduler.dispatch()).isEqualTo(1);
            gateway.complete(3, "NO_DATA", 0);
            await().atMost(Duration.ofSeconds(5)).until(() -> "NO_DATA".equals(status(tasks.getFirst())));
            call(HttpMethod.POST, "/api/v1/backfill/tasks/" + tasks.getFirst() + "/retry", admin, null, 200);
            assertThat(scheduler.dispatch()).isEqualTo(1);
            gateway.complete(4, "REJECTED", 0);
            await().atMost(Duration.ofSeconds(5)).until(() -> "FAILED".equals(status(tasks.getFirst())));

            // 自动补采：按最近几天缺数的小时建任务，来源 AUTO，下发时操作人是 system
            jdbc.update("insert into eh_validity_hour (dau_id, factor_code, hour_at, site_id, status, calc_at) "
                    + "values (?, 'w01018', ?, ?, 'MISSING', ?)", online, LocalDateTime.parse("2026-05-01T10:00:00"),
                    siteId, LocalDateTime.now());
            scheduler.runAuto();
            Map<String, Object> auto = jdbc.queryForMap("select * from eh_backfill_task where dau_id = ? "
                    + "and source = 'AUTO'", online);
            assertThat(auto.get("status")).isEqualTo("QUEUED");
            assertThat(scheduler.dispatch()).isEqualTo(1);
            assertThat(gateway.calls.get(5).origin()).isEqualTo(CommandGateway.Origin.SYSTEM);
            assertThat(gateway.calls.get(5).params().get("BeginTime")).isEqualTo("20260501180000");
        }
    }
}
