package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.platform.data.store.DataTables;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 监测数据配置 {@code eh.data.*}。
 */
@Data
@ConfigurationProperties(prefix = "eh.data")
public class DataProperties {

    /** 实时数据保留天数：整月都过期的分表直接删掉，0 表示不清理 */
    private int rtdRetentionDays = 90;
    /** 分钟数据保留天数，同上；小时、日数据不清理 */
    private int minuteRetentionDays = 400;
    /** 其他数据（2013、2021、2041 等）和现场机信息保留天数，按到达时间分批删除，0 表示不清理 */
    private int otherRetentionDays = 400;
    /** 入库队列容量（按报文条数），满了丢弃并计数 */
    private int queueCapacity = 50_000;
    /** 实时数据表、统计数据宽表、导出、其他数据一次最多查多长，超过返回 400 */
    private QuerySpan queryMaxSpan = new QuerySpan();
    /** 一次导出最多选多少个站点 */
    private int exportMaxSites = 500;
    /**
     * 数据时间的合理窗口（平台侧兜底，接入层另有校验）：早于现在 maxPastDays 天、晚于现在 maxFutureDays 天的数据
     * 不入库、不建分表，0 表示不限
     */
    private int maxPastDays = 5 * 366;
    private int maxFutureDays = 31;
    /** 数据时间晚于现在多久的不当最新值（监测总览、地图） */
    private Duration latestFutureTolerance = Duration.ofMinutes(10);

    @Data
    public static class QuerySpan {
        private Duration rtd = Duration.ofDays(31);
        private Duration minute = Duration.ofDays(93);
        private Duration hour = Duration.ofDays(5 * 366);
        private Duration day = Duration.ofDays(10 * 366);
        /** 其他数据（2013、2021、2041 等） */
        private Duration other = Duration.ofDays(366);

        public Duration of(DataTables.Kind kind) {
            return switch (kind) {
                case RTD -> rtd;
                case MINUTE -> minute;
                case HOUR -> hour;
                case DAY -> day;
            };
        }
    }
}
