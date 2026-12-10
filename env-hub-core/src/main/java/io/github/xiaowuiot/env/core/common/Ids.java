package io.github.xiaowuiot.env.core.common;

/**
 * 全局 ID 入口。实体在持久化前（{@code @PrePersist}）拿不到 Spring Bean，所以由自动配置在启动时把
 * {@link IdGenerator} 装进来；单元测试里没有装配时用节点 0 的默认实例。
 */
public final class Ids {

    private static volatile IdGenerator generator = new IdGenerator(0);

    private Ids() {
    }

    public static long next() {
        return generator.nextId();
    }

    public static void install(IdGenerator idGenerator) {
        generator = idGenerator;
    }
}
