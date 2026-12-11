package io.github.xiaowuiot.env.integration.openapi;

import io.github.xiaowuiot.env.core.common.PageResult;

import java.time.Instant;

/**
 * 开放接口查报警的来源，由报警模块提供一个实现（Bean）。没有实现时 {@code /open/v1/alarms} 返回「功能未启用」。
 * <p>
 * 实现要按当前身份（开放令牌放进 SecurityContext 的组织）过滤数据范围，和后台报警列表一致。
 */
@FunctionalInterface
public interface OpenAlarmSource {

    /**
     * @param status OPEN / ACKED / CLOSED，空表示全部
     * @param begin  首次发生时间不早于，空表示不限
     * @param end    首次发生时间早于，空表示不限
     * @return 报警列表，新的在前；元素是报警模块的列表视图
     */
    PageResult<?> page(String status, Instant begin, Instant end, int page, int size);
}
