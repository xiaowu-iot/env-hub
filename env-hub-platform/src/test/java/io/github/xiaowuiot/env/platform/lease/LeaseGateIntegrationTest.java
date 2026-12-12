package io.github.xiaowuiot.env.platform.lease;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.alarm.AlarmEngine;
import io.github.xiaowuiot.env.platform.common.RetentionJob;
import io.github.xiaowuiot.env.platform.data.DataRetentionJob;
import io.github.xiaowuiot.env.platform.validity.ValidityService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 租约挂到各个后台活上：别的平台节点持有租约时，本节点的报警引擎、完整性补算、数据保留清理都不跑；
 * 接管回来后照常跑，补采把上一任没跑完的任务重新排队。
 * <p>
 * 「别的节点」直接写 eh_lease 模拟；结束时把租约还给本节点，不影响别的测试。
 */
class LeaseGateIntegrationTest extends IntegrationTestSupport {

    private static final List<String> ALL = List.of(Leases.ALARM, Leases.VALIDITY, Leases.BACKFILL,
            Leases.RETENTION);

    @Autowired
    Leases leases;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EventBus bus;
    @Autowired
    AlarmEngine engine;
    @Autowired
    ValidityService validity;
    @Autowired
    RetentionJob retention;
    @Autowired
    DataRetentionJob dataRetention;

    @Test
    void jobsRunOnlyOnTheHolder() throws Exception {
        String admin = admin();
        String s = suffix();
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "租约站" + s,
                "siteType", "WASTEWATER"), 200));
        call(HttpMethod.PUT, "/api/v1/sites/" + site + "/factors", admin, List.of(Map.of("factorCode", "w01018",
                "upperLimit", 100)), 200);
        String mn = ("LS" + s + "000000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017"), 200));
        Instant now = clock.instant();
        jdbc.update("update eh_dau set created_at = ? where id = ?", db(now.minus(Duration.ofHours(10))), dau);
        engine.invalidateLimits();
        long rule = createdId(call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "租约" + s,
                "type", "OVER_LIMIT", "scope", "SITE", "scopeIds", List.of(site), "params", Map.of("consecutive", 1),
                "level", 2), 200));
        DeviceRef ref = new DeviceRef(mn, dau, site, "租约站" + s, 1L);
        long audit = Ids.next();
        jdbc.update("insert into eh_audit_log (id, module, action, success, created_at, updated_at) "
                + "values (?, 'test', 'lease', true, ?, ?)", audit, db(now.minus(Duration.ofDays(400))),
                db(now.minus(Duration.ofDays(400))));
        long other = Ids.next();
        jdbc.update("insert into eh_other_data (id, dau_id, cn, data_time, received_at, data_json) "
                + "values (?, ?, '3020', ?, ?, '{}')", other, dau, db(now.minus(Duration.ofDays(500))),
                db(now.minus(Duration.ofDays(500))));
        long task = Ids.next();
        jdbc.update("insert into eh_backfill_task (id, dau_id, site_id, period, begin_time, end_time, status, source, "
                + "created_at, started_at) values (?, ?, ?, 'HOUR', ?, ?, 'RUNNING', 'MANUAL', ?, ?)", task, dau, site,
                db(now.minus(Duration.ofHours(5))), db(now.minus(Duration.ofHours(5))), db(now), db(now));

        try {
            // 别的节点拿着全部租约
            ALL.forEach(this::otherNodeHolds);
            leases.renewNow();
            ALL.forEach(name -> assertThat(leases.holds(name)).as(name).isFalse());
            assertThat(engine.active()).isFalse();

            // 报警：事件来了也不判断
            rtd(ref, "150");
            rtd(ref, "160");
            engine.tick();
            Thread.sleep(1500);
            assertThat(alarms(rule, dau)).isZero();
            // 完整性补算、保留期清理都不跑
            validity.recomputeRecent();
            assertThat(jdbc.queryForObject("select count(*) from eh_validity_hour where dau_id = ?", Integer.class,
                    dau)).isZero();
            retention.purge();
            dataRetention.purge();
            assertThat(exists("eh_audit_log", audit)).isTrue();
            assertThat(exists("eh_other_data", other)).isTrue();
            // 补采：上一任的任务还在跑（没接管之前不动）
            assertThat(taskStatus(task)).isEqualTo("RUNNING");

            // 持有者失联，租约到期：本节点接管
            ALL.forEach(this::otherNodeExpired);
            leases.renewNow();
            ALL.forEach(name -> assertThat(leases.holds(name)).as(name).isTrue());
            assertThat(engine.active()).isTrue();
            assertThat(taskStatus(task)).as("接管时把上一任没跑完的任务重新排队").isEqualTo("QUEUED");

            // 接管后引擎异步加载规则和限值：等的过程中持续来数据，机器慢时也能判到
            await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofSeconds(1)).until(() -> {
                rtd(ref, "170");
                return alarms(rule, dau) == 1;
            });
            validity.recomputeRecent();
            assertThat(jdbc.queryForObject("select count(*) from eh_validity_hour where dau_id = ?", Integer.class,
                    dau)).isPositive();
            retention.purge();
            dataRetention.purge();
            assertThat(exists("eh_audit_log", audit)).isFalse();
            assertThat(exists("eh_other_data", other)).isFalse();
        } finally {
            ALL.forEach(this::otherNodeExpired);
            leases.renewNow();
            jdbc.update("delete from eh_backfill_task where id = ?", task);
        }
    }

    private void otherNodeHolds(String name) {
        LocalDateTime until = db(clock.instant().plus(Duration.ofDays(1)));
        if (jdbc.update("update eh_lease set holder = 'other-node', expires_at = ? where name = ?", until, name) == 0) {
            jdbc.update("insert into eh_lease (name, holder, expires_at, updated_at) values (?, 'other-node', ?, ?)",
                    name, until, until);
        }
    }

    private void otherNodeExpired(String name) {
        jdbc.update("update eh_lease set expires_at = ? where name = ? and holder = 'other-node'",
                db(clock.instant().minus(Duration.ofMinutes(1))), name);
    }

    private void rtd(DeviceRef ref, String value) {
        bus.publish(new HubEvent.RtdReported(ref, "2017", Instant.now(), false,
                Map.of("w01018", Map.of("Rtd", value, "Flag", "N")), Instant.now()));
    }

    private int alarms(long rule, long dau) {
        Integer n = jdbc.queryForObject("select count(*) from eh_alarm where rule_id = ? and dau_id = ?", Integer.class,
                rule, dau);
        return n == null ? 0 : n;
    }

    private boolean exists(String table, long id) {
        Integer n = jdbc.queryForObject("select count(*) from " + table + " where id = ?", Integer.class, id);
        return n != null && n > 0;
    }

    private String taskStatus(long id) {
        return jdbc.queryForObject("select status from eh_backfill_task where id = ?", String.class, id);
    }

    private static LocalDateTime db(Instant t) {
        return LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
