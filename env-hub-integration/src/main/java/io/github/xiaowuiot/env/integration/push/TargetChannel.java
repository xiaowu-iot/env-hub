package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.integration.push.deliver.Deliverer;
import io.github.xiaowuiot.env.integration.push.outbox.OutboxStore;
import io.github.xiaowuiot.env.integration.push.outbox.OutboxWriter;
import io.github.xiaowuiot.env.integration.support.Backoff;
import io.github.xiaowuiot.env.integration.support.CircuitBreaker;
import io.github.xiaowuiot.env.integration.support.RateLimiter;
import io.github.xiaowuiot.env.integration.support.RecentErrors;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 一个推送目标的投递通道：有界内存队列 + 一个虚拟线程投递。
 * <pre>
 *  事件 ──offer──▶ 内存队列 ──▶ 投递 ──成功──▶ 完成
 *                   │ 满了          │ 失败：就地退避重试 inlineRetries 次
 *                   ▼               ▼ 还失败 / 熔断打开
 *                 outbox（落库）◀────┘
 *                   │ 到期、熔断关闭时优先取出重发；累计失败 maxAttempts 次进死信
 * </pre>
 * 一个目标坏了只影响它自己的队列和线程；熔断打开期间内存队列整体转存 outbox，内存不会被坏目标撑爆，
 * 进程重启也不丢。消息 ID 从生成到重发都不变，投递语义是「至少一次」，接收方按 ID 幂等。
 */
@Slf4j
final class TargetChannel implements AutoCloseable {

    /**
     * 通道的运行参数。
     *
     * @param configVersion 目标记录的版本号：配置改了就重建通道
     */
    record Settings(long targetId, String name, String type, int rateLimit, int maxAttempts, long configVersion) {
    }

    /** 各通道共用的东西。 */
    record Context(IntegrationProperties.Push props, OutboxStore outbox, OutboxWriter writer, Backoff backoff,
                   Clock clock, MeterRegistry meters) {
    }

    private final Settings settings;
    private final Deliverer deliverer;
    private final Context ctx;
    private final ArrayBlockingQueue<PushMessage> queue;
    private final CircuitBreaker breaker;
    private final RateLimiter limiter;
    private final TargetStats stats;
    private final RecentErrors failures;
    private final Thread worker;
    private volatile boolean running = true;
    /** 有新落库的消息，下一轮立即查 outbox，不用等轮询间隔。 */
    private volatile boolean outboxHint = true;
    private Instant nextOutboxCheck = Instant.EPOCH;
    private volatile String lastError;
    private volatile Instant lastErrorAt;

    TargetChannel(Settings settings, Deliverer deliverer, Context ctx) {
        this.settings = settings;
        this.deliverer = deliverer;
        this.ctx = ctx;
        var p = ctx.props();
        this.queue = new ArrayBlockingQueue<>(Math.max(16, p.getQueueCapacity()));
        this.breaker = new CircuitBreaker(p.getBreakerFailureThreshold(), p.getBreakerOpenDuration(),
                p.getBreakerMaxOpenDuration(), ctx.clock());
        this.limiter = RateLimiter.of(settings.rateLimit());
        this.stats = new TargetStats(settings.targetId(), ctx.meters(), queue::size);
        this.failures = new RecentErrors(p.getRecentFailures());
        this.worker = Thread.ofVirtual().name("eh-push-" + settings.targetId()).start(this::loop);
    }

    Settings settings() {
        return settings;
    }

    TargetStats stats() {
        return stats;
    }

    RecentErrors failures() {
        return failures;
    }

    int queued() {
        return queue.size();
    }

    CircuitBreaker.Snapshot breaker() {
        return breaker.snapshot();
    }

    String lastError() {
        return lastError;
    }

    Instant lastErrorAt() {
        return lastErrorAt;
    }

    /** 事件总线线程调用，不阻塞：队列满了直接转存 outbox。 */
    void offer(PushMessage message) {
        if (!queue.offer(message)) {
            spill(List.of(message), ctx.clock().instant(), Messages.get("push.channel.queueFull"));
        }
    }

    /** 提示有新的 outbox 记录（落库完成、死信重投）。 */
    void hintOutbox() {
        outboxHint = true;
    }

    // ======================= 投递循环 =======================

    private void loop() {
        while (running) {
            try {
                Duration open = breaker.remainingOpen();
                if (!open.isZero()) {
                    // 熔断中：内存里的消息转存 outbox，线程歇着，到点再探测
                    spillQueue(Messages.get("push.channel.breakerOpen", String.valueOf(lastError)));
                    Thread.sleep(Math.clamp(open.toMillis(), 20L, 1000L));
                    continue;
                }
                List<PushMessage> due = claimOutbox();
                if (!due.isEmpty()) {
                    relay(due);
                    continue;
                }
                List<PushMessage> fresh = pollFresh();
                if (!fresh.isEmpty()) {
                    deliverFresh(fresh);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                // 数据库抖动等意外：记下来，歇一会儿继续，绝不让投递线程退出
                log.error("推送目标 {} 投递循环异常", settings.name(), e);
                recordError(Messages.get("push.channel.loopError", String.valueOf(e)));
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private List<PushMessage> claimOutbox() {
        Instant now = ctx.clock().instant();
        if (!outboxHint && now.isBefore(nextOutboxCheck)) {
            return List.of();
        }
        outboxHint = false;
        nextOutboxCheck = now.plus(ctx.props().getOutboxPollInterval());
        int limit = Math.max(deliverer.maxBatch(), ctx.props().getOutboxBatch());
        List<PushMessage> due = ctx.outbox().claimDue(settings.targetId(), now, limit, ctx.props().getOutboxLease());
        if (due.size() >= limit) {
            // 取满了说明还有，下一轮接着取：恢复后先把积压送完，再送新的，大致保持先后顺序
            outboxHint = true;
        }
        return due;
    }

    private List<PushMessage> pollFresh() throws InterruptedException {
        PushMessage first = queue.poll(200, TimeUnit.MILLISECONDS);
        if (first == null) {
            return List.of();
        }
        stats.backlog(queue.size() + 1);
        int max = deliverer.maxBatch();
        if (max == 1) {
            return List.of(first);
        }
        List<PushMessage> batch = new ArrayList<>(max);
        batch.add(first);
        queue.drainTo(batch, max - 1);
        return batch;
    }

    /** 新消息：失败了就地退避重试几次，还不行就交给 outbox。 */
    private void deliverFresh(List<PushMessage> batch) throws InterruptedException {
        List<PushMessage> remaining = batch;
        int failures = 0;
        while (!remaining.isEmpty()) {
            if (!breaker.tryAcquire()) {
                spill(remaining, ctx.clock().instant(), Messages.get("push.channel.breakerOpen", String.valueOf(lastError)));
                return;
            }
            Deliverer.Result r = deliver(remaining);
            remaining = remaining.subList(Math.min(r.delivered(), remaining.size()), remaining.size());
            if (r.success()) {
                breaker.onSuccess();
                return;
            }
            breaker.onFailure();
            failures++;
            if (!r.retryable()) {
                List<PushMessage> rejected = rejected(remaining);
                dead(rejected, failures, r.error());
                remaining = remaining.subList(rejected.size(), remaining.size());
                continue;
            }
            if (failures > ctx.props().getInlineRetries() || breaker.state() == CircuitBreaker.State.OPEN) {
                int attempts = failures;
                List<PushMessage> withAttempts = remaining.stream().map(m -> m.withAttempts(attempts)).toList();
                spill(withAttempts, ctx.clock().instant().plus(ctx.backoff().delay(attempts)), r.error());
                return;
            }
            // 就地重试的等待不超过 5 秒：再长就该交给 outbox，别占着线程
            Thread.sleep(Math.min(ctx.backoff().delay(failures).toMillis(), 5_000));
        }
    }

    /** outbox 里取出的消息：成功删除，失败更新次数和下次时间，超过上限进死信。 */
    private void relay(List<PushMessage> due) {
        int chunkSize = deliverer.maxBatch();
        for (int i = 0; i < due.size(); i += chunkSize) {
            List<PushMessage> chunk = due.subList(i, Math.min(due.size(), i + chunkSize));
            if (!running || !breaker.tryAcquire()) {
                ctx.outbox().release(ids(due.subList(i, due.size())));
                return;
            }
            Deliverer.Result r = deliver(chunk);
            int ok = Math.min(r.delivered(), chunk.size());
            if (ok > 0) {
                ctx.outbox().delete(ids(chunk.subList(0, ok)));
            }
            if (r.success()) {
                breaker.onSuccess();
                continue;
            }
            breaker.onFailure();
            List<PushMessage> failed = chunk.subList(ok, chunk.size());
            // 整批成败的（Webhook 批量）整批计一次失败；逐条投递的只有出错那条真的失败了，其余没轮到
            List<PushMessage> charged = deliverer.atomicBatch() ? failed : failed.subList(0, 1);
            Instant now = ctx.clock().instant();
            for (PushMessage m : charged) {
                int attempts = m.attempts() + 1;
                if (!r.retryable() || attempts >= maxAttempts()) {
                    ctx.outbox().markDead(m.id(), attempts, r.error());
                    stats.dead(1);
                } else {
                    ctx.outbox().reschedule(m.id(), attempts, now.plus(ctx.backoff().delay(attempts)), r.error());
                }
            }
            List<PushMessage> untouched = new ArrayList<>(failed.subList(charged.size(), failed.size()));
            untouched.addAll(due.subList(Math.min(due.size(), i + chunkSize), due.size()));
            ctx.outbox().release(ids(untouched));
            if (!r.retryable()) {
                // 对端拒收的已进死信，剩下的下一轮立即再试
                outboxHint = true;
            }
            return;
        }
    }

    private Deliverer.Result deliver(List<PushMessage> batch) {
        long wait = limiter.reserve(batch.size());
        if (wait > 0) {
            try {
                Thread.sleep(Duration.ofNanos(wait));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Deliverer.Result.failure(0, Messages.get("push.deliver.interrupted"), true, Duration.ZERO);
            }
        }
        Deliverer.Result r;
        try {
            r = deliverer.deliver(batch);
        } catch (RuntimeException e) {
            r = Deliverer.Result.failure(0, e.toString(), true, Duration.ZERO);
        }
        if (r.delivered() > 0) {
            stats.delivered(r.delivered(), r.latency());
        }
        if (!r.success()) {
            stats.failed(r.latency());
            int failedIndex = Math.min(r.delivered(), batch.size() - 1);
            failures.add(ctx.clock().instant(), String.valueOf(batch.get(failedIndex).id()), r.error());
            recordError(r.error());
        }
        return r;
    }

    private List<PushMessage> rejected(List<PushMessage> remaining) {
        return deliverer.atomicBatch() ? remaining : remaining.subList(0, 1);
    }

    private void dead(List<PushMessage> messages, int attempts, String error) {
        for (PushMessage m : messages) {
            ctx.writer().submit(OutboxStore.Entry.dead(m.withAttempts(m.attempts() + attempts), error));
        }
        stats.dead(messages.size());
        log.warn("推送目标 {} 拒收 {} 条消息，已进死信：{}", settings.name(), messages.size(), error);
    }

    private void spill(List<PushMessage> messages, Instant next, String error) {
        for (PushMessage m : messages) {
            OutboxStore.Entry entry = m.attempts() >= maxAttempts()
                    ? OutboxStore.Entry.dead(m, error) : OutboxStore.Entry.pending(m, next, error);
            ctx.writer().submit(entry);
        }
        stats.spilled(messages.size());
    }

    private void spillQueue(String reason) {
        if (queue.isEmpty()) {
            return;
        }
        List<PushMessage> drained = new ArrayList<>(queue.size());
        queue.drainTo(drained);
        spill(drained, ctx.clock().instant().plus(breaker.remainingOpen()), reason);
    }

    private int maxAttempts() {
        return settings.maxAttempts() > 0 ? settings.maxAttempts() : ctx.props().getMaxAttempts();
    }

    private void recordError(String error) {
        lastError = error;
        lastErrorAt = ctx.clock().instant();
    }

    private static List<Long> ids(List<PushMessage> messages) {
        return messages.stream().map(PushMessage::id).toList();
    }

    /**
     * 停止投递：等正在进行的一批结束（最多几秒），内存里剩下的转存 outbox，下次启动或新通道接着送。
     */
    @Override
    public void close() {
        running = false;
        try {
            if (!worker.join(Duration.ofSeconds(5))) {
                worker.interrupt();
                worker.join(Duration.ofSeconds(2));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        List<PushMessage> rest = new ArrayList<>(queue.size());
        queue.drainTo(rest);
        spill(rest, ctx.clock().instant(), Messages.get("push.channel.closed"));
        deliverer.close();
        stats.unregister();
    }
}
