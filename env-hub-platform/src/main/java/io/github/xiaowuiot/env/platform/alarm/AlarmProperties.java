package io.github.xiaowuiot.env.platform.alarm;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 报警引擎配置 {@code eh.alarm.*}。
 */
@Data
@ConfigurationProperties(prefix = "eh.alarm")
public class AlarmProperties {

    /** 关掉后不判断报警（报警记录、处置接口照常可用） */
    private boolean enabled = true;
    /** 离线、密钥到期、转发中断的检查间隔 */
    private Duration tickInterval = Duration.ofSeconds(30);
    /** 缺数检查间隔（完整性每 10 分钟补算一次，不用查得太勤） */
    private Duration missingInterval = Duration.ofMinutes(5);
    /** 持续中的报警最近值、次数最多多久写一次库（恢复、关闭立即写） */
    private Duration progressInterval = Duration.ofMinutes(1);
    /** 规则兜底刷新间隔（集群下别的节点改了规则） */
    private Duration ruleRefreshInterval = Duration.ofMinutes(1);
    /** 订阅队列容量（每个分区），满了丢弃新来的并计数 */
    private int queueCapacity = 20_000;
    /** 并行判断的分区数，同一数采仪固定在一个分区里，保证顺序 */
    private int partitions = 4;
    /** 报警写库队列容量 */
    private int writeQueueCapacity = 20_000;
    /** 转发中断报警看哪些分类的链路（LinkStatus.category） */
    private List<String> forwardCategories = new ArrayList<>(List.of("forward"));
}
