package io.github.xiaowuiot.env.platform.dashboard;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 首页概览：按数据范围计数，受限用户不返回待激活、未登记数；到达率按今天已过判定时间的小时算。
 */
class DashboardTest extends IntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EventBus bus;
    @Autowired
    ZoneId zone;

    @Test
    void overviewCountsWithinScope() throws Exception {
        String admin = admin();
        String s = suffix();
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "概" + s, "parentId", 1),
                200));
        long siteId = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org, "name", "概览" + s,
                "siteType", "WASTEGAS", "lng", 113.9, "lat", 22.5), 200));
        String mn = ("DB" + s + "000000000000000000000000").substring(0, 24);
        long dauId = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", "2017"), 200));
        jdbc.update("update eh_dau set created_at = ? where id = ?", LocalDateTime.now(ZoneOffset.UTC).minusDays(2),
                dauId);
        jdbc.update("insert into eh_device_state (dau_id, online, connection_count, encrypted, key_expiring, "
                + "updated_at) values (?, true, 1, false, true, ?)", dauId, LocalDateTime.now());
        jdbc.update("insert into eh_command_record (id, dau_id, mn, cn, status, attempts, data_count, source, sent_at) "
                + "values (?, ?, ?, '2061', 'SUCCESS', 1, 3, 'AUTO', ?)", Ids.next(), dauId, mn,
                LocalDateTime.now(ZoneOffset.UTC));
        // 今天第一个已经过了判定时间的小时有数据
        Instant now = clock.instant();
        Instant first = now.atZone(zone).truncatedTo(ChronoUnit.DAYS).toInstant();
        boolean hasHour = !now.isBefore(first.plus(Duration.ofMinutes(80)));
        if (hasHour) {
            bus.publish(new HubEvent.StatReported(new DeviceRef(mn, dauId, siteId, "概览", org), "2017", "2061",
                    HubEvent.Period.HOUR, first, false, false, null, Map.of("a21026", Map.of("Avg", "1", "Flag", "N")),
                    Instant.now()));
            await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("select count(*) from "
                    + "eh_stat_hour_" + first.atZone(ZoneOffset.UTC).getYear() + " where dau_id = ?", Long.class,
                    dauId) == 1);
        }

        JsonNode all = call(HttpMethod.GET, "/api/v1/dashboard/overview", admin, null, 200).get("data");
        assertThat(all.get("pendingActivationCount").isNull()).isFalse();
        assertThat(all.get("unregisteredCount").isNull()).isFalse();
        assertThat(all.get("siteCount").asInt()).isGreaterThanOrEqualTo(1);

        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "dash" + s,
                "name", "概览" + s, "permissions", List.of("dashboard:view")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "o" + s, "displayName", "o",
                "password", "Passw0rd1", "orgId", org, "roleIds", List.of(role)), 200);
        String user = login("o" + s, "Passw0rd1");
        JsonNode mine = call(HttpMethod.GET, "/api/v1/dashboard/overview", user, null, 200).get("data");
        assertThat(mine.get("siteCount").asInt()).isEqualTo(1);
        assertThat(mine.get("dauCount").asInt()).isEqualTo(1);
        assertThat(mine.get("onlineCount").asInt()).isEqualTo(1);
        assertThat(mine.get("onlineRate").decimalValue()).isEqualByComparingTo("100");
        assertThat(mine.get("keyExpiringCount").asInt()).isEqualTo(1);
        assertThat(mine.get("pendingActivationCount").isNull()).isTrue();
        assertThat(mine.get("unregisteredCount").isNull()).isTrue();
        assertThat(mine.at("/sites/0/name").asString()).isEqualTo("概览" + s);
        assertThat(mine.at("/sites/0/state").asString()).isEqualTo("OK");
        assertThat(mine.get("recentCommands")).hasSize(1);
        assertThat(mine.at("/recentCommands/0/cn").asString()).isEqualTo("2061");
        assertThat(mine.at("/recentCommands/0/siteName").asString()).isEqualTo("概览" + s);
        if (hasHour) {
            assertThat(mine.at("/arrivalByHour/0/hour").asInt()).isZero();
            assertThat(mine.at("/arrivalByHour/0/rate").decimalValue()).isEqualByComparingTo("100");
            assertThat(mine.get("todayArrivalRate").isNull()).isFalse();
        }
        call(HttpMethod.GET, "/api/v1/dashboard/overview", null, null, 401);
    }
}
