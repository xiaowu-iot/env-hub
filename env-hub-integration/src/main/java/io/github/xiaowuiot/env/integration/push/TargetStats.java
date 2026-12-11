package io.github.xiaowuiot.env.integration.push;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;

/**
 * 一个目标的投递统计：累计值给页面实时看，增量按分钟落库（{@link PushStatStore}），同时注册 Micrometer 指标。
 */
public final class TargetStats {

    /**
     * 一段时间内的增量。
     */
    public record Delta(long success, long failure, long dead, long spilled, long latencyMsSum, long latencyCount,
                        int maxBacklog) {
        public boolean empty() {
            return success == 0 && failure == 0 && dead == 0 && spilled == 0 && maxBacklog == 0;
        }
    }

    private final LongAdder success = new LongAdder();
    private final LongAdder failure = new LongAdder();
    private final LongAdder dead = new LongAdder();
    private final LongAdder spilled = new LongAdder();
    private final LongAdder latencyNanos = new LongAdder();
    private final LongAdder latencyCount = new LongAdder();
    private final AtomicInteger maxBacklog = new AtomicInteger();
    private final ReentrantLock flushLock = new ReentrantLock();
    private Delta flushed = new Delta(0, 0, 0, 0, 0, 0, 0);

    private final MeterRegistry meters;
    private final List<Meter> registered = new ArrayList<>();
    private final Counter successCounter;
    private final Counter failureCounter;
    private final Counter deadCounter;
    private final Counter spilledCounter;
    private final Timer latencyTimer;

    public TargetStats(long targetId, MeterRegistry meters, IntSupplier backlog) {
        this.meters = meters;
        String target = String.valueOf(targetId);
        this.successCounter = register(Counter.builder("eh.push.messages").tag("target", target).tag("result", "success")
                .description("推送成功条数").register(meters));
        this.failureCounter = register(Counter.builder("eh.push.messages").tag("target", target).tag("result", "failure")
                .description("推送失败次数").register(meters));
        this.deadCounter = register(Counter.builder("eh.push.messages").tag("target", target).tag("result", "dead")
                .description("进死信条数").register(meters));
        this.spilledCounter = register(Counter.builder("eh.push.messages").tag("target", target).tag("result", "spilled")
                .description("落 outbox 条数").register(meters));
        this.latencyTimer = register(Timer.builder("eh.push.latency").tag("target", target)
                .description("单次投递耗时").register(meters));
        register(Gauge.builder("eh.push.backlog", backlog, IntSupplier::getAsInt).tag("target", target)
                .description("内存队列积压").register(meters));
    }

    private <M extends Meter> M register(M meter) {
        registered.add(meter);
        return meter;
    }

    public void delivered(int n, Duration latency) {
        success.add(n);
        successCounter.increment(n);
        latency(latency);
    }

    public void failed(Duration latency) {
        failure.increment();
        failureCounter.increment();
        latency(latency);
    }

    public void dead(int n) {
        dead.add(n);
        deadCounter.increment(n);
    }

    public void spilled(int n) {
        spilled.add(n);
        spilledCounter.increment(n);
    }

    public void backlog(int size) {
        maxBacklog.accumulateAndGet(size, Math::max);
    }

    private void latency(Duration latency) {
        latencyNanos.add(latency.toNanos());
        latencyCount.increment();
        latencyTimer.record(latency);
    }

    public long success() {
        return success.sum();
    }

    public long failure() {
        return failure.sum();
    }

    public long dead() {
        return dead.sum();
    }

    public long spilled() {
        return spilled.sum();
    }

    public double averageLatencyMs() {
        long n = latencyCount.sum();
        return n == 0 ? 0 : latencyNanos.sum() / 1_000_000.0 / n;
    }

    /** 取出自上次以来的增量（分钟统计落库用）。 */
    public Delta drainDelta() {
        flushLock.lock();
        try {
            Delta now = new Delta(success.sum(), failure.sum(), dead.sum(), spilled.sum(),
                    latencyNanos.sum() / 1_000_000, latencyCount.sum(), maxBacklog.getAndSet(0));
            Delta delta = new Delta(now.success - flushed.success, now.failure - flushed.failure,
                    now.dead - flushed.dead, now.spilled - flushed.spilled, now.latencyMsSum - flushed.latencyMsSum,
                    now.latencyCount - flushed.latencyCount, now.maxBacklog);
            flushed = now;
            return delta;
        } finally {
            flushLock.unlock();
        }
    }

    /** 目标删除或重建时注销指标，避免 Micrometer 里留下僵尸序列。 */
    public void unregister() {
        registered.forEach(meters::remove);
    }
}
