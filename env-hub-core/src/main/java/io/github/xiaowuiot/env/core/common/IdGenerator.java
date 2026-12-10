package io.github.xiaowuiot.env.core.common;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 雪花 ID：41 位毫秒时间戳（起点 2026-01-01）+ 10 位节点号 + 12 位序列号，单节点每毫秒 4096 个。
 * <p>
 * 时钟回拨时沿用上一次的时间戳继续发号（序列号用完再等），不会生成重复 ID。
 * 用 {@link ReentrantLock} 而不是 synchronized，避免在虚拟线程上钉住载体线程。
 */
public final class IdGenerator {

    private static final long EPOCH = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();
    private static final int NODE_BITS = 10;
    private static final int SEQ_BITS = 12;
    private static final long MAX_NODE = (1L << NODE_BITS) - 1;
    private static final long SEQ_MASK = (1L << SEQ_BITS) - 1;

    private final long node;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private long lastMillis = -1;
    private long sequence;

    public IdGenerator(long node) {
        this(node, Clock.systemUTC());
    }

    public IdGenerator(long node, Clock clock) {
        if (node < 0 || node > MAX_NODE) {
            throw new IllegalArgumentException("节点号必须在 0~" + MAX_NODE + " 之间：" + node);
        }
        this.node = node;
        this.clock = clock;
    }

    public long nextId() {
        lock.lock();
        try {
            long now = Math.max(clock.millis(), lastMillis);
            if (now == lastMillis) {
                sequence = (sequence + 1) & SEQ_MASK;
                if (sequence == 0) {
                    now = waitNextMillis(now);
                }
            } else {
                sequence = 0;
            }
            lastMillis = now;
            return ((now - EPOCH) << (NODE_BITS + SEQ_BITS)) | (node << SEQ_BITS) | sequence;
        } finally {
            lock.unlock();
        }
    }

    /** 从 ID 中取出生成时间。 */
    public static Instant timeOf(long id) {
        return Instant.ofEpochMilli((id >>> (NODE_BITS + SEQ_BITS)) + EPOCH);
    }

    private long waitNextMillis(long current) {
        long now = clock.millis();
        while (now <= current) {
            Thread.onSpinWait();
            now = clock.millis();
        }
        return now;
    }
}
