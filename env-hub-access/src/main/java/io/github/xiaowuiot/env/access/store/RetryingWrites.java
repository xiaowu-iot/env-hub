package io.github.xiaowuiot.env.access.store;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * 一定要写进库的活：失败了按退避一直重试，直到写成功或者不再需要（被更新的值取代）。
 * <p>
 * 用在「内存先换上、库后写」的地方：现场机改了密码、换了密钥，平台内存里已经按新值校验和解密，库里写不进去时
 * 不能就此作罢——缓存一过期回到旧值，现场机就被拒绝或者数据解不开。调用方在写成功之前把新值钉在内存里，
 * 写成功后再放开。
 * <p>
 * 每次尝试都排进 {@link AsyncWriter}（和其他写库保持先后顺序）；第一次失败、之后每失败 {@value #ALERT_EVERY} 次
 * 打一条错误日志（运维告警），写成功时打一条恢复日志。日志里只有说明和 MN，不带密码、密钥。
 */
@Slf4j
public final class RetryingWrites implements AutoCloseable {

    static final int ALERT_EVERY = 10;

    private final AsyncWriter writer;
    private final Duration initial;
    private final Duration max;
    private final ScheduledExecutorService timer;
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicLong failures = new AtomicLong();

    /**
     * @param initial 第一次重试前等多久，之后每次翻倍
     * @param max     重试间隔的上限
     */
    public RetryingWrites(AsyncWriter writer, Duration initial, Duration max) {
        this.writer = writer;
        this.initial = initial;
        this.max = max;
        this.timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "eh-access-retry");
            t.setDaemon(true);
            return t;
        });
    }

    /** 默认 1 秒起、最长 1 分钟一次。 */
    public RetryingWrites(AsyncWriter writer) {
        this(writer, Duration.ofSeconds(1), Duration.ofMinutes(1));
    }

    /**
     * 排队写库。
     *
     * @param what      写的是什么（日志用）
     * @param subject   关联对象（MN），日志用
     * @param needed    每次尝试前问一下还要不要写：被更新的值取代了就不写了
     * @param task      写库，抛异常表示失败
     * @param onSuccess 写成功之后（放开内存里钉住的值、让缓存失效）
     */
    public void submit(String what, String subject, BooleanSupplier needed, Runnable task, Runnable onSuccess) {
        pending.incrementAndGet();
        enqueue(new Job(what, subject, needed, task, onSuccess));
    }

    /** 还没写成功的条数（含正在等重试的）。 */
    public int pending() {
        return pending.get();
    }

    /** 累计失败次数。 */
    public long failures() {
        return failures.get();
    }

    private void attempt(Job job) {
        if (!job.needed.getAsBoolean()) {
            pending.decrementAndGet();
            return;
        }
        try {
            job.task.run();
        } catch (RuntimeException e) {
            failures.incrementAndGet();
            int n = ++job.attempts;
            Duration delay = delay(n);
            if (n == 1 || n % ALERT_EVERY == 0) {
                log.error("{}（{}）写库失败第 {} 次，{} 毫秒后重试，写成功之前内存里保持新值：{}", job.what, job.subject, n,
                        delay.toMillis(), e.toString());
            }
            later(job, delay);
            return;
        }
        pending.decrementAndGet();
        if (job.attempts > 0) {
            log.info("{}（{}）重试 {} 次后写库成功", job.what, job.subject, job.attempts);
        }
        job.onSuccess.run();
    }

    /**
     * 排进写库队列（用留给关键写入的余量）。连余量都满了也不能丢：过一会再排，直到排上为止。
     */
    private void enqueue(Job job) {
        if (writer.offerCritical(job.what, () -> attempt(job))) {
            return;
        }
        int n = ++job.queueFull;
        Duration delay = delay(n);
        if (n == 1 || n % ALERT_EVERY == 0) {
            log.error("{}（{}）写库队列已满，第 {} 次没排上，{} 毫秒后再排，写成功之前内存里保持新值", job.what,
                    job.subject, n, delay.toMillis());
        }
        later(job, delay);
    }

    private void later(Job job, Duration delay) {
        try {
            timer.schedule(() -> enqueue(job), delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException closed) {
            pending.decrementAndGet();
        }
    }

    Duration delay(int attempts) {
        long ms = initial.toMillis();
        for (int i = 1; i < attempts && ms < max.toMillis(); i++) {
            ms *= 2;
        }
        return Duration.ofMillis(Math.min(ms, max.toMillis()));
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }

    private static final class Job {
        final String what;
        final String subject;
        final BooleanSupplier needed;
        final Runnable task;
        final Runnable onSuccess;
        int attempts;
        /** 排队时队列满了几次 */
        int queueFull;

        Job(String what, String subject, BooleanSupplier needed, Runnable task, Runnable onSuccess) {
            this.what = what;
            this.subject = subject;
            this.needed = needed;
            this.task = task;
            this.onSuccess = onSuccess;
        }
    }
}
