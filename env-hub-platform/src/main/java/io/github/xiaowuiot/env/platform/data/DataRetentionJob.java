package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.platform.data.store.DataTables;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 监测数据保留：实时、分钟数据的分表整月都过了保留期就整张删掉（比逐行删快得多，也不留碎片）。
 * 小时、日数据不清理。
 */
@Slf4j
public class DataRetentionJob {

    private final DataTables tables;
    private final DataProperties props;
    private final Clock clock;

    public DataRetentionJob(DataTables tables, DataProperties props, Clock clock) {
        this.tables = tables;
        this.props = props;
        this.clock = clock;
    }

    @Scheduled(cron = "0 40 3 * * *")
    public void purge() {
        purge(DataTables.Kind.RTD, props.getRtdRetentionDays());
        purge(DataTables.Kind.MINUTE, props.getMinuteRetentionDays());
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
