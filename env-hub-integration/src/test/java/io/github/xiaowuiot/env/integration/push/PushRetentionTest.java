package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.RetentionJob;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 推送的死信、分钟统计由平台的保留期任务按表名清理（平台不依赖互联模块）。
 * 和推送中心的测试共用同一个 Spring 上下文配置。
 */
@SpringBootTest(classes = IntegrationTestApplication.class, properties = {
        "eh.integration.outbound.allow-loopback=true",
        "eh.integration.push.backoff-initial=PT0.05S",
        "eh.integration.push.backoff-max=PT0.2S",
        "eh.integration.push.inline-retries=1",
        "eh.integration.push.outbox-poll-interval=PT0.2S",
        "eh.integration.push.breaker-failure-threshold=100"
})
@AutoConfigureMockMvc
class PushRetentionTest {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    RetentionJob retention;
    @Autowired
    Clock clock;

    private LocalDateTime ago(int days) {
        return DbTimes.toDb(clock.instant().minus(Duration.ofDays(days)));
    }

    private void outbox(long id, String status, LocalDateTime updated) {
        jdbc.update("insert into eh_push_outbox (id, target_id, event_type, mn, occurred_at, payload, status, attempts, "
                + "next_attempt_at, created_at, updated_at, version) values (?, ?, 'DATA_HOUR', 'X', ?, '{}', ?, 10, ?, "
                + "?, ?, 0)", id, Ids.next(), updated, status, updated, updated, updated);
    }

    private boolean exists(String table, long id) {
        return jdbc.queryForObject("select count(*) from " + table + " where id = ?", Integer.class, id) > 0;
    }

    @Test
    void deadLettersAndOldStatsArePurgedByThePlatform() {
        long oldDead = Ids.next();
        long newDead = Ids.next();
        long oldPending = Ids.next();
        outbox(oldDead, "DEAD", ago(40));
        outbox(newDead, "DEAD", ago(1));
        // 积压中的不按保留期删（那是队列，由推送自己的上限管）
        outbox(oldPending, "PENDING", ago(40));
        long oldStat = Ids.next();
        long newStat = Ids.next();
        for (Object[] s : new Object[][]{{oldStat, ago(10)}, {newStat, ago(0)}}) {
            jdbc.update("insert into eh_push_stat_minute (id, target_id, minute_at, created_at, updated_at) "
                    + "values (?, ?, ?, ?, ?)", s[0], Ids.next(), s[1], s[1], s[1]);
        }

        assertThat(retention.purgeAll()).containsKeys("eh_push_outbox", "eh_push_stat_minute");

        assertThat(exists("eh_push_outbox", oldDead)).isFalse();
        assertThat(exists("eh_push_outbox", newDead)).isTrue();
        assertThat(exists("eh_push_outbox", oldPending)).isTrue();
        assertThat(exists("eh_push_stat_minute", oldStat)).isFalse();
        assertThat(exists("eh_push_stat_minute", newStat)).isTrue();
        jdbc.update("delete from eh_push_outbox where id in (?, ?)", newDead, oldPending);
    }
}
