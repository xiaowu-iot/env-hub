package io.github.xiaowuiot.env.access.store;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 接入层写库的单线程队列：Netty IO 线程里不能等数据库，写库的活都交给它，按提交顺序执行（先插入后更新不会乱）。
 * 队列有上限，满了丢弃并计数（数据库卡住时不能把内存撑爆）。
 */
@Slf4j
public final class AsyncWriter implements AutoCloseable {

    private static final int QUEUE_LIMIT = 100_000;

    private final ThreadPoolExecutor executor;
    private final AtomicLong dropped = new AtomicLong();

    public AsyncWriter(String name) {
        this.executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(QUEUE_LIMIT), r -> {
                    Thread t = new Thread(r, name);
                    t.setDaemon(true);
                    return t;
                });
    }

    /** 排队执行，出错只打日志。 */
    public Future<?> submit(String what, Runnable task) {
        try {
            return executor.submit(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    log.warn("{}失败：{}", what, e.toString());
                }
            });
        } catch (RejectedExecutionException e) {
            if (dropped.incrementAndGet() % 1000 == 1) {
                log.warn("写库队列已满，{}被丢弃（累计 {} 条）", what, dropped.get());
            }
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
    }

    public long dropped() {
        return dropped.get();
    }

    /** 等队列里已有的活做完（测试用）。 */
    public void flush() {
        try {
            executor.submit(() -> {
            }).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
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
