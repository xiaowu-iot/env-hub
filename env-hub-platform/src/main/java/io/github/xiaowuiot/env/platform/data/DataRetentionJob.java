package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.lease.Leases;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 监测数据保留：实时、分钟数据的分表整月都过了保留期就整张删掉（比逐行删快得多，也不留碎片）。
 * 小时、日数据不清理。其他数据和现场机信息是普通表，按到达时间分批删除。
 */
@Slf4j
public class DataRetentionJob {

    private final DataTables tables;
    private final DataProperties props;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private final Leases leases;

    /** 每批删多少行，避免一次删太多长时间锁表 */
    static final int BATCH = 5_000;

    public DataRetentionJob(DataTables tables, DataProperties props, Clock clock, JdbcTemplate jdbc, Leases leases) {
        this.leases = leases;
        this.tables = tables;
        this.props = props;
        this.clock = clock;
        this.jdbc = jdbc;
    }

    /** 多个平台节点时只有持有租约的节点清理。 */
    @Scheduled(cron = "0 40 3 * * *")
    public void purge() {
        if (!leases.holds(Leases.RETENTION)) {
            return;
        }
        purge(DataTables.Kind.RTD, props.getRtdRetentionDays());
        purge(DataTables.Kind.MINUTE, props.getMinuteRetentionDays());
        purgeRows("eh_other_data", props.getOtherRetentionDays());
        purgeRows("eh_site_info", props.getOtherRetentionDays());
    }

    /** @return 删掉的行数 */
    int purgeRows(String table, int days) {
        if (days <= 0) {
            return 0;
        }
        Object cutoff = DbTimes.toDb(clock.instant().minus(Duration.ofDays(days)));
        int total = 0;
        try {
            int n;
            do {
                n = jdbc.update("delete from " + table + " where received_at < ? limit " + BATCH, cutoff);
                total += n;
            } while (n == BATCH);
            if (total > 0) {
                log.info("{} 删除超过保留期（{} 天）的数据 {} 行", table, days, total);
            }
        } catch (RuntimeException e) {
            log.warn("清理 {} 过期数据失败：{}", table, e.toString());
        }
        return total;
    }

    /** @return 删掉的表数 */
    int purge(DataTables.Kind kind, int days) {
        if (days <= 0) {
            return 0;
        }
        Instant cutoff = clock.instant().minus(Duration.ofDays(days));
        int n = 0;
        try {
            for (String table : tables.list(kind)) {
                // 这张表里最晚的数据也早于保留期起点
                if (!DataTables.periodEnd(kind, table).isAfter(cutoff)) {
                    tables.drop(table);
                    log.info("{} 已整月超过保留期（{} 天），删除", table, days);
                    n++;
                }
            }
        } catch (RuntimeException e) {
            log.warn("清理过期监测数据失败：{}", e.toString());
        }
        return n;
    }
}
