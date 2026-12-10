package io.github.xiaowuiot.env.core.ops;

import java.time.Instant;
import java.util.Objects;

/**
 * 一条对外通信链路的当前状态：推送目标、808 转发、809 上下级、流媒体服务器……
 * 给平台监控页面汇总显示，各模块通过 {@link LinkStatusProvider} 提供。
 *
 * @param category 分类编码：push、forward、jt809-lower、jt809-upper、media；前端按它分组和翻译
 * @param id       链路在分类内的标识（配置 ID 等）
 * @param name     显示名（用户配置的名称）
 * @param state    状态
 * @param detail   补充说明（已按当前语言），没有为空
 * @param since    最近一次活动或状态变化的时间，不知道为空
 */
public record LinkStatus(String category, String id, String name, State state, String detail, Instant since) {

    public enum State {
        /** 正常 */
        UP,
        /** 部分可用：有重试、积压或部分连接断开 */
        DEGRADED,
        /** 不可用：断开、熔断、启动失败 */
        DOWN,
        /** 已停用或未启动 */
        STOPPED
    }

    public LinkStatus {
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(state, "state");
    }
}
