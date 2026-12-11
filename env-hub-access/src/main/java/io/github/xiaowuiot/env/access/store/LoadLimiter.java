package io.github.xiaowuiot.env.access.store;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 每个时间窗最多放行多少次（固定时间窗计数，默认窗口 1 秒）。限制没在缓存里的 MN 触发查库：有人换着随机 MN 发报文时，
 * 超过的直接按"还没查到"处理（这一帧不收），不打到数据库。也用来给自动建档这类动作限速。
 */
public final class LoadLimiter {

    private final int permits;
    private final long windowNanos;
    /** 高 32 位是窗口序号，低 32 位是这个窗口里已放行的次数 */
    private final AtomicLong window = new AtomicLong();

    /** @param perSecond 每秒最多几次，0 或负数表示不限 */
    public LoadLimiter(int perSecond) {
        this(perSecond, 1000);
    }

    /**
     * @param permits      每个窗口最多几次，0 或负数表示不限
     * @param windowMillis 窗口长度（毫秒）
     */
    public LoadLimiter(int permits, long windowMillis) {
        this.permits = permits;
        this.windowNanos = Math.max(1, windowMillis) * 1_000_000L;
    }

    public boolean tryAcquire() {
        if (permits <= 0) {
            return true;
        }
        long slot = (System.nanoTime() / windowNanos) & 0xFFFFFFFFL;
        while (true) {
            long w = window.get();
            long s = w >>> 32;
            int n = (int) w;
            long next = s == slot ? w + 1 : (slot << 32) | 1;
            if (s == slot && n >= permits) {
                return false;
            }
            if (window.compareAndSet(w, next)) {
                return true;
            }
        }
    }
}
