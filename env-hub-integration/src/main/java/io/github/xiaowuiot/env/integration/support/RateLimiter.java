package io.github.xiaowuiot.env.integration.support;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * 令牌桶限速（每秒）：每秒补 {@code permitsPerSecond} 个，桶容量等于一秒的量（允许一秒内的突发）。
 * <p>
 * {@link #reserve} 预占令牌并返回要等多久，调用方自己睡（虚拟线程里睡没有代价）。允许透支：
 * 一次要的比桶里多时先欠着，后面的请求按欠账排队，这样批量投递不会因为一批比桶大而永远拿不到令牌。
 */
public final class RateLimiter {

    private static final RateLimiter UNLIMITED = new RateLimiter(0, System::nanoTime);

    private final double permitsPerNano;
    private final double capacity;
    private final LongSupplier nanoTime;
    private final ReentrantLock lock = new ReentrantLock();
    private double tokens;
    private long last;

    /**
     * @param permitsPerSecond 每秒放行数，0 或负数表示不限
     * @param nanoTime         单调时钟，测试时可替换
     */
    public RateLimiter(int permitsPerSecond, LongSupplier nanoTime) {
        this.permitsPerNano = permitsPerSecond <= 0 ? 0 : permitsPerSecond / (double) TimeUnit.SECONDS.toNanos(1);
        this.capacity = Math.max(permitsPerSecond, 0);
        this.nanoTime = nanoTime;
        this.tokens = capacity;
        this.last = nanoTime.getAsLong();
    }

    public static RateLimiter of(int permitsPerSecond) {
        return permitsPerSecond <= 0 ? UNLIMITED : new RateLimiter(permitsPerSecond, System::nanoTime);
    }

    public boolean unlimited() {
        return permitsPerNano == 0;
    }

    /** 预占 permits 个令牌，返回需要等待的纳秒数，0 表示立即可用。 */
    public long reserve(int permits) {
        if (unlimited()) {
            return 0;
        }
        lock.lock();
        try {
            long now = nanoTime.getAsLong();
            tokens = Math.min(capacity, tokens + (now - last) * permitsPerNano);
            last = now;
            tokens -= permits;
            return tokens >= 0 ? 0 : (long) Math.ceil(-tokens / permitsPerNano);
        } finally {
            lock.unlock();
        }
    }
}
