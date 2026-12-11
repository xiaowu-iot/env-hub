package io.github.xiaowuiot.env.ai.patrol;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 运维值守配置 {@code eh.ai.patrol.*}。巡检全靠规则，不依赖 AI 总开关：AI 关着时也照样巡检，有模型时附讲解。
 */
@Data
@ConfigurationProperties(prefix = "eh.ai.patrol")
public class PatrolProperties {

    /** 定时巡检开关（手动「立即巡检」不受它影响）。 */
    private boolean enabled = true;
    /** 巡检时间（cron，按业务时区 eh.zone），默认每天 8:30。 */
    private String cron = "0 30 8 * * *";
    /** 离线超过多少分钟算离线设备。 */
    private int offlineMinutes = 30;
    /** 组织的在线率低于多少（%）算问题。 */
    private double onlineRateMin = 90;
    /** 最近 24 小时缺多少个小时的小时数据算缺数。 */
    private int missingHours = 3;
    /** 转发积压多少条算问题。 */
    private long backlog = 1000;
    /** 1011 回的时钟偏差超过多少秒算问题。 */
    private long clockOffsetSeconds = 120;
    /** 同一类发现最多列多少条，其余并成一条「还有 N 条」。 */
    private int maxPerKind = 100;
    /** 巡检报告保留天数。 */
    private int retentionDays = 90;
}
