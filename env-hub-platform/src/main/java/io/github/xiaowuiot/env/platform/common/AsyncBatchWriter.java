package io.github.xiaowuiot.env.platform.common;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/**
 * 异步攒批写入：调用方 {@link #offer} 只入有界队列、从不阻塞；一个虚拟线程按批取出交给 sink 写库。
 * <p>
 * 用在审计日志、登录日志、在线记录这类「丢几条可以接受、但绝不能拖慢主流程」的写入上。
 * 写库失败按退避重试几次，仍失败就丢弃并计数；关闭时在超时内把剩余数据写完（优雅停机）。
 */
@Slf4j
public final class AsyncBatchWriter<T> implements AutoCloseable {

    private static final int MAX_RETRIES = 3;

    private final String name;
    private final BlockingQueue<T> queue;
    private final int maxBatch;
    private final Duration linger;
    private final Consumer<List<T>> sink;
    private final Thread worker;
    private final LongAdder written = new LongAdder();
    private final LongAdder dropped = new LongAdder();
    private volatile boolean running = true;

    public AsyncBatchWriter(String name, int capacity, int maxBatch, Duration linger, Consumer<List<T>> sink) {
        this.name = name;
        this.queue = new ArrayBlockingQueue<>(capacity);
        this.maxBatch = maxBatch;
        this.linger = linger;
        this.sink = sink;
        this.worker = Thread.ofVirtual().name("eh-writer-" + name).start(this::run);
    }

    /** 放入队列；队列满时丢弃并返回 false。 */
    public boolean offer(T item) {
        if (running && queue.offer(item)) {
            return true;
        }
        dropped.increment();
        if (dropped.sum() % 1000 == 1) {
            log.warn("写入队列 {} 已满，累计丢弃 {} 条", name, dropped.sum());
        }
        return false;
    }

    public long written() {
        return written.sum();
    }

    public long dropped() {
        return dropped.sum();
    }

    public int pending() {
        return queue.size();
    }

    private void run() {
        List<T> batch = new ArrayList<>(maxBatch);
        while (running || !queue.isEmpty()) {
            try {
                T first = queue.poll(linger.toMillis(), TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, maxBatch - 1);
                write(batch);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } finally {
                batch.clear();
            }
        }
    }

    private void write(List<T> batch) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                sink.accept(List.copyOf(batch));
                written.add(batch.size());
                return;
            } catch (RuntimeException e) {
                if (attempt >= MAX_RETRIES || !running) {
                    dropped.add(batch.size());
                    log.warn("写入队列 {} 写库失败，丢弃 {} 条：{}", name, batch.size(), e.toString());
                    return;
                }
                // 数据库短暂不可用时退避重试：200ms、400ms……
                Thread.sleep(200L << (attempt - 1));
            }
        }
    }

    /** 停止接收新数据，在 5 秒内写完剩余的。 */
    @Override
    public void close() {
        running = false;
        try {
            if (!worker.join(Duration.ofSeconds(5))) {
                worker.interrupt();
                log.warn("写入队列 {} 关闭超时，剩余 {} 条未写入", name, queue.size());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
