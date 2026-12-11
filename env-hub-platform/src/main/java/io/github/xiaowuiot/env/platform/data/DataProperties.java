package io.github.xiaowuiot.env.platform.data;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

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
}
