package io.github.xiaowuiot.env.integration.support;

/**
 * 后台改了互联配置。运行时组件在事务提交后收到它，热更新内存里的订阅索引、通道，不用重启。
 *
 * @param area 哪一块配置
 * @param id   改动的记录 ID，整体刷新时为空
 */
public record ConfigChanged(Area area, Long id) {

    public enum Area {
        /** 推送目标、订阅 */
        PUSH
    }
}
