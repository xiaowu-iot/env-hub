package io.github.xiaowuiot.env.ai.patrol;

/**
 * 定时巡检「这次该不该我跑」：多个 platform 节点同时开着时只让一个跑。默认总是跑（单节点）；
 * 集群部署时换成按租约判断的实现（注册成 Bean 即可替换）。手动「立即巡检」不经过它。
 */
@FunctionalInterface
public interface PatrolRunGuard {

    /** @param task 任务名，比如 {@code ai-patrol} */
    boolean shouldRun(String task);
}
