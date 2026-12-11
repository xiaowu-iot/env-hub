package io.github.xiaowuiot.env.core.retention;

import java.time.Instant;

/**
 * 接入层流水表的保留期删除（由接入模块实现，开了接入角色时有这个 bean）：上下线记录、命令记录和命令时间线、
 * 未登记 / 待激活设备。平台的保留期任务决定保留多久、何时跑（按租约），调这里删。
 * 都按批删、只删已经结束的（没下线的上线记录、进行中的命令不删），返回删了多少行。
 */
public interface AccessRetention {

    /** 未登记设备（台账里没有的 MN）。 */
    String UNKNOWN = "UNKNOWN";
    /** 待激活设备（2025 联网激活，MN 为空、按硬件序号）。 */
    String ACTIVATION = "ACTIVATION";

    /** 删掉 {@code before} 之前就已经下线的上下线记录（eh_online_log）。 */
    int purgeOnlineLogs(Instant before);

    /** 删掉 {@code before} 之前下发、已经结束的命令记录（eh_command_record）和它们的时间线（eh_command_event），返回命令条数。 */
    int purgeCommands(Instant before);

    /**
     * 删掉最后一次出现在 {@code before} 之前的未登记 / 待激活设备记录（eh_pending_device）。
     *
     * @param kind       {@link #UNKNOWN} 或 {@link #ACTIVATION}，null 表示两种都删
     * @param includeNew 是否连还没处理的（NEW）也删；false 只删已登记、已忽略的
     */
    int purgePendingDevices(String kind, Instant before, boolean includeNew);
}
