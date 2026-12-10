package io.github.xiaowuiot.env.integration.push.deliver;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.push.PushMessage;

import java.time.Duration;
import java.util.List;

/**
 * 投递器：把一批消息送到一个目标。每个目标一个实例，只被该目标的投递线程调用（不需要线程安全）。
 * <p>
 * 约定：
 * <ul>
 *   <li>按顺序投递，返回成功了前几条（{@link Result#delivered()}），后面的由调用方重试；</li>
 *   <li>不抛异常，失败通过 {@link Result} 返回，并说明值不值得重试；</li>
 *   <li>连接类资源（MQTT 连接、Kafka 生产者）懒建立、出错后重建，{@link #close()} 释放。</li>
 * </ul>
 */
public interface Deliverer extends AutoCloseable {

    Result deliver(List<PushMessage> batch);

    /** 一次最多交给 {@link #deliver} 几条。 */
    default int maxBatch() {
        return 1;
    }

    /**
     * 一批是不是整体成败（Webhook 批量模式一次请求一个数组）。整体成败时，对端明确拒收意味着整批都不收；
     * 否则只有出错的那一条被拒，后面的还可以继续发。
     */
    default boolean atomicBatch() {
        return false;
    }

    @Override
    default void close() {
    }

    /**
     * @param delivered 成功的条数（从第一条开始连续成功的）
     * @param error     失败原因，全部成功为空
     * @param retryable 失败是否值得重试：对端 5xx、超时、连不上值得；对端明确拒绝（4xx）不值得，直接进死信
     * @param latency   本次投递耗时
     */
    record Result(int delivered, String error, boolean retryable, Duration latency) {

        public static Result success(int delivered, Duration latency) {
            return new Result(delivered, null, false, latency);
        }

        public static Result failure(int delivered, String error, boolean retryable, Duration latency) {
            return new Result(delivered, error == null ? Messages.get("push.deliver.unknown") : error, retryable, latency);
        }

        public boolean success() {
            return error == null;
        }
    }
}
