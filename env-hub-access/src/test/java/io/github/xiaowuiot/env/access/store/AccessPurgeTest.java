package io.github.xiaowuiot.env.access.store;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 接入层流水表的保留期删除：分批删、只删已经结束的（没下线的上线记录、进行中的命令留着），命令连同时间线一起删
 */
class AccessPurgeTest {

    private JdbcTemplate jdbc;
    private final Instant now = Instant.parse("2026-12-11T00:00:00Z");

    @BeforeEach
    void setUp() throws Exception {
        SimpleDriverDataSource ds = new SimpleDriverDataSource(new org.h2.Driver(),
                "jdbc:h2:mem:purge" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("create table eh_online_log (id bigint primary key, dau_id bigint, online_at datetime(3), "
                + "offline_at datetime(3))");
        jdbc.execute("create table eh_command_record (id bigint primary key, sent_at datetime(3), status varchar(16))");
        jdbc.execute("create table eh_command_event (id bigint primary key, command_id bigint)");
        jdbc.execute("create table eh_pending_device (id bigint primary key, kind varchar(16), last_seen datetime(3), "
                + "status varchar(16))");
    }

    private Object old(int days) {
        return Db.toDb(now.minus(Duration.ofDays(days)));
    }

    @Test
    void onlineLogsAndCommands() {
        for (int i = 0; i < 25; i++) {
            jdbc.update("insert into eh_online_log values (?, 1, ?, ?)", i, old(200), old(199));
        }
        jdbc.update("insert into eh_online_log values (100, 1, ?, null)", old(300));
        jdbc.update("insert into eh_online_log values (101, 1, ?, ?)", old(10), old(9));
        AccessPurge purge = new AccessPurge(jdbc, 10);
        assertThat(purge.purgeOnlineLogs(now.minus(Duration.ofDays(180)))).isEqualTo(25);
        assertThat(jdbc.queryForList("select id from eh_online_log order by id", Long.class)).containsExactly(100L, 101L);

        jdbc.update("insert into eh_command_record values (1, ?, 'SUCCESS')", old(200));
        jdbc.update("insert into eh_command_record values (2, ?, 'RECEIVING')", old(200));
        jdbc.update("insert into eh_command_record values (3, ?, 'TIMEOUT')", old(10));
        jdbc.update("insert into eh_command_event values (11, 1)");
        jdbc.update("insert into eh_command_event values (12, 1)");
        jdbc.update("insert into eh_command_event values (13, 3)");
        assertThat(purge.purgeCommands(now.minus(Duration.ofDays(180)))).isEqualTo(1);
        assertThat(jdbc.queryForList("select id from eh_command_record order by id", Long.class)).containsExactly(2L, 3L);
        assertThat(jdbc.queryForList("select id from eh_command_event order by id", Long.class)).containsExactly(13L);
    }

    @Test
    void pendingDevices() {
        jdbc.update("insert into eh_pending_device values (1, 'UNKNOWN', ?, 'NEW')", old(40));
        jdbc.update("insert into eh_pending_device values (2, 'UNKNOWN', ?, 'REGISTERED')", old(40));
        jdbc.update("insert into eh_pending_device values (3, 'ACTIVATION', ?, 'NEW')", old(40));
        jdbc.update("insert into eh_pending_device values (4, 'ACTIVATION', ?, 'NEW')", old(1));
        AccessPurge purge = new AccessPurge(jdbc);
        Instant cutoff = now.minus(Duration.ofDays(30));
        assertThat(purge.purgePendingDevices(null, cutoff, false)).isEqualTo(1);
        assertThat(purge.purgePendingDevices("ACTIVATION", cutoff, true)).isEqualTo(1);
        assertThat(jdbc.queryForList("select id from eh_pending_device order by id", Long.class)).containsExactly(1L, 4L);
    }
}
