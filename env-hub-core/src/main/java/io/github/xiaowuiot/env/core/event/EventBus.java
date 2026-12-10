package io.github.xiaowuiot.env.core.event;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 事件总线：接入层发布，平台、推送、WebSocket、AI 各自订阅。
 * <p>
 * 约定：
 * <ul>
 *   <li>{@link #publish} 从不阻塞，可以在 Netty IO 线程里直接调用；订阅者处理不过来时按 {@link Overflow} 丢弃并计数。</li>
 *   <li>每个订阅者有自己的队列和消费线程（虚拟线程），一个订阅者慢或出错不影响其他订阅者。</li>
 *   <li>同一数采仪的事件在同一订阅者里保持顺序（按 MN 分区）。</li>
 * </ul>
 * 单机实现见 {@link LocalEventBus}；集群部署时换成基于消息队列的实现，接口不变。
 */
public interface EventBus {

    void publish(HubEvent event);

    /** 逐条处理。 */
    Subscription subscribe(Spec spec, Handler handler);

    /** 批量处理：一次最多拿到 {@link Spec#maxBatch()} 条，适合攒批写库。 */
    Subscription subscribeBatch(Spec spec, BatchHandler handler);

    /** 某类事件当前有没有订阅者。构造代价高的事件（原始报文）发布前先判断。 */
    boolean hasSubscribers(EventType type);

    List<Stats> stats();

    @FunctionalInterface
    interface Handler {
        void onEvent(HubEvent event) throws Exception;
    }

    @FunctionalInterface
    interface BatchHandler {
        void onEvents(List<HubEvent> events) throws Exception;
    }

    interface Subscription extends AutoCloseable {
        String name();

        Stats stats();

        /** 取消订阅；队列里剩余的事件在 {@code drainTimeout} 内处理完。 */
        void close(Duration drainTimeout);

        @Override
        default void close() {
            close(Duration.ofSeconds(5));
        }
    }

    enum Overflow {
        /** 丢弃新来的（默认，适合入库：保住已排队的连续数据） */
        DROP_NEWEST,
        /** 丢弃最老的（适合实时展示：只关心最新） */
        DROP_OLDEST
    }

    /**
     * 订阅参数。
     *
     * @param name        订阅者名字，用于日志和监控
     * @param types       关心的事件类型，空集合表示全部
     * @param capacity    每个分区的队列容量
     * @param overflow    队列满时的策略
     * @param partitions  分区数（并发消费数），同一 MN 固定落在一个分区
     * @param maxBatch    批量处理时一批最多几条
     */
    record Spec(String name, Set<EventType> types, int capacity, Overflow overflow, int partitions, int maxBatch) {

        public Spec {
            Objects.requireNonNull(name, "name");
            types = types == null || types.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(types));
            if (capacity <= 0 || partitions <= 0 || maxBatch <= 0) {
                throw new IllegalArgumentException("capacity、partitions、maxBatch 必须大于 0");
            }
        }

        public static Spec of(String name, EventType... types) {
            return new Spec(name, types.length == 0 ? Set.of() : EnumSet.of(types[0], types), 8192,
                    Overflow.DROP_NEWEST, 1, 1);
        }

        public Spec capacity(int capacity) {
            return new Spec(name, types, capacity, overflow, partitions, maxBatch);
        }

        public Spec overflow(Overflow overflow) {
            return new Spec(name, types, capacity, overflow, partitions, maxBatch);
        }

        public Spec partitions(int partitions) {
            return new Spec(name, types, capacity, overflow, partitions, maxBatch);
        }

        public Spec maxBatch(int maxBatch) {
            return new Spec(name, types, capacity, overflow, partitions, maxBatch);
        }

        public boolean accepts(EventType type) {
            return types.isEmpty() || types.contains(type);
        }
    }

    /**
     * 订阅者统计。
     *
     * @param delivered 已交给处理器的事件数
     * @param dropped   队列满被丢弃的事件数
     * @param failed    处理器抛异常的次数
     * @param queued    当前排队数
     */
    record Stats(String name, long delivered, long dropped, long failed, int queued) {
    }
}
