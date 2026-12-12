package io.github.xiaowuiot.env.integration.push.outbox;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * outbox 异步批量写：事件总线的消费线程、投递线程只往这里丢，由一个虚拟线程攒批写库。
 * <p>
 * 数据库短暂不可用时保留这一批、隔一秒重试；队列本身也满了（数据库长时间不可用）才丢弃并计数——
 * 这时候推送已经全面不可用，日志会持续告警。
 */
@Slf4j
public final class OutboxWriter implements AutoCloseable {

    private static final int BATCH = 500;

    private final OutboxStore store;
    private final ArrayBlockingQueue<OutboxStore.Entry> queue;
    private final LongAdder written = new LongAdder();
    private final LongAdder dropped = new LongAdder();
    /** 写库在投递线程和关闭流程之间互斥，避免 flush 时和后台线程抢同一批。 */
    private final ReentrantLock writeLock = new ReentrantLock();
    private volatile Thread worker;
    private volatile boolean running = true;
    private volatile Runnable afterWrite = () -> {
    };

    public OutboxWriter(OutboxStore store, int capacity) {
        this.store = store;
        this.queue = new ArrayBlockingQueue<>(Math.max(1000, capacity));
        this.worker = startWorker();
    }

    private Thread startWorker() {
        return Thread.ofVirtual().name("eh-push-outbox-writer").start(this::loop);
    }

    /**
     * 关闭之后重新打开（推送中心停了再启时用）：等上一个写入线程退出，再起一个新的。已经开着时什么也不做。
     */
    public synchronized void reopen() {
        if (running) {
            return;
        }
        Thread old = worker;
        if (old != null && old.isAlive()) {
            try {
                if (!old.join(Duration.ofSeconds(10))) {
                    old.interrupt();
                    old.join(Duration.ofSeconds(5));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        running = true;
        worker = startWorker();
    }

    /** 写入线程是否在运行（关闭之后为 false）。 */
    public boolean isOpen() {
        return running;
    }

    /** 写完一批后的回调（通知投递线程去 outbox 取）。 */
    public void onWritten(Runnable callback) {
        this.afterWrite = callback;
    }

    public boolean submit(OutboxStore.Entry entry) {
        if (queue.offer(entry)) {
            return true;
        }
        dropped.increment();
        if (dropped.sum() % 1000 == 1) {
            log.error("推送 outbox 写队列已满（数据库可能不可用），已丢弃 {} 条消息", dropped.sum());
        }
        return false;
    }

    public int queued() {
        return queue.size();
    }

    public long written() {
        return written.sum();
    }

    public long dropped() {
        return dropped.sum();
    }

    private void loop() {
        List<OutboxStore.Entry> batch = new ArrayList<>(BATCH);
        while (running || !queue.isEmpty()) {
            try {
                OutboxStore.Entry first = queue.poll(200, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, BATCH - 1);
                writeWithRetry(batch);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                batch.clear();
            }
        }
    }

    private void writeWithRetry(List<OutboxStore.Entry> batch) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            writeLock.lock();
            try {
                store.save(batch);
                written.add(batch.size());
                afterWrite.run();
                return;
            } catch (RuntimeException e) {
                if (attempt >= 30 || !running) {
                    dropped.add(batch.size());
                    log.error("推送 outbox 写库连续失败，丢弃 {} 条消息", batch.size(), e);
                    return;
                }
                if (attempt == 1) {
                    log.warn("推送 outbox 写库失败，稍后重试：{}", e.toString());
                }
            } finally {
                writeLock.unlock();
            }
            Thread.sleep(Duration.ofSeconds(1));
        }
    }

    /** 同步把队列里剩下的写完（停机时用）。 */
    public void flush() {
        List<OutboxStore.Entry> rest = new ArrayList<>();
        queue.drainTo(rest);
        if (rest.isEmpty()) {
            return;
        }
        writeLock.lock();
        try {
            store.save(rest);
            written.add(rest.size());
        } catch (RuntimeException e) {
            dropped.add(rest.size());
            log.error("停机时写 outbox 失败，丢弃 {} 条消息", rest.size(), e);
        } finally {
            writeLock.unlock();
        }
    }

    @Override
    public synchronized void close() {
        running = false;
        Thread worker = this.worker;
        try {
            if (!worker.join(Duration.ofSeconds(10))) {
                worker.interrupt();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        flush();
    }
}
