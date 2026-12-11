package io.github.xiaowuiot.env.platform.backfill;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 补采配置 {@code eh.backfill.*}。
 */
@Data
@ConfigurationProperties(prefix = "eh.backfill")
public class BackfillProperties {

    /**
     * 整点前后不下发（现场机在整点上传小时数据，避开高峰）：{@code 58-5} 表示每小时 58 分到下一小时 5 分不发，
     * 按协议时区（北京时间）算；空表示不避开
     */
    private String avoidMinutes = "58-5";
    /** 超时的任务最多试几次（含第一次） */
    private int maxAttempts = 2;
    /** 每条提取命令收到 9011 之后多久没有回包或执行结果算超时 */
    private Duration commandTimeout = Duration.ofSeconds(60);
    private Auto auto = new Auto();

    @Data
    public static class Auto {
        /** 自动补采：每天固定时间按缺数的小时生成任务 */
        private boolean enabled = false;
        /** 每天几点（业务时区，HH:mm） */
        private String time = "02:30";
        /** 回看最近几天 */
        private int lookbackDays = 3;
    }
}
