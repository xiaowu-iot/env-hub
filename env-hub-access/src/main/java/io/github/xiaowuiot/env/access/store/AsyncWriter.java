package io.github.xiaowuiot.env.access.store;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 接入层写库的单线程队列：Netty IO 线程里不能等数据库，写库的活都交给它，按提交顺序执行（先插入后更新不会乱）。
 * 队列有上限，满了丢弃并计数（数据库卡住时不能把内存撑爆）。
 * <p>
 * 普通写入（设备状态、未登记计数、抓包、命令时间线这类高频的）只能用到 {@value #QUEUE_LIMIT} 条；
 * 一定要写进库的（新密钥、新密码，见 {@link RetryingWrites}）走 {@link #offerCritical}，另外留了
 * {@value #CRITICAL_RESERVE} 条的余量，普通写入把队列占满时它们还排得进去，和普通写入仍按提交顺序执行。
 */
@Slf4j
public final class AsyncWriter implements AutoCloseable {

    static final int QUEUE_LIMIT = 100_000;
    static final int CRITICAL_RESERVE = 10_000;

    private final ThreadPoolExecutor executor;
    private final int limit;
    private final AtomicLong dropped = new AtomicLong();

    public AsyncWriter(String name) {
        this(name, QUEUE_LIMIT);
    }

    /** @param limit 普通写入的队列上限（测试用小值） */
    AsyncWriter(String name, int limit) {
        this.limit = limit;
        this.executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(limit + CRITICAL_RESERVE), r -> {
                    Thread t = new Thread(r, name);
                    t.setDaemon(true);
                    return t;
                });
    }

    /**
     * 排队执行，出错只打日志。队列满了丢弃并计数，返回的 future 以 {@link RejectedExecutionException} 失败，
     * 调用方能知道这次没排上。
     */
    public Future<?> submit(String what, Runnable task) {
        if (executor.getQueue().size() >= limit) {
            return reject(what, new RejectedExecutionException("写库队列已满"));
        }
        try {
            return executor.submit(wrap(what, task));
        } catch (RejectedExecutionException e) {
            return reject(what, e);
        }
    }

    /**
     * 一定要写的活：可以用到留给它的余量。连余量也满了（或者已经关闭）返回 false，调用方自己过一会再试。
     */
    public boolean offerCritical(String what, Runnable task) {
        try {
            executor.execute(wrap(what, task));
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    private static Runnable wrap(String what, Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.warn("{}失败：{}", what, e.toString());
            }
        };
    }

    private Future<?> reject(String what, RejectedExecutionException e) {
        if (dropped.incrementAndGet() % 1000 == 1) {
            log.warn("写库队列已满，{}被丢弃（累计 {} 条）", what, dropped.get());
        }
        return CompletableFuture.failedFuture(e);
    }

    public long dropped() {
        return dropped.get();
    }

    /** 队列里排着多少条。 */
    public int queued() {
        return executor.getQueue().size();
    }

    /** 等队列里已有的活做完（测试用）。 */
    public void flush() {
        try {
            executor.submit(() -> {
            }).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException
                 | RejectedExecutionException e) {
            log.warn("等写库队列超时：{}", e.toString());
        }
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
