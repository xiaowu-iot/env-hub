package io.github.xiaowuiot.env.access.store;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 每秒最多放行多少次（固定时间窗计数）。限制没在缓存里的 MN 触发查库：有人换着随机 MN 发报文时，
 * 超过的直接按"还没查到"处理（这一帧不收），不打到数据库。
 */
public final class LoadLimiter {

    private final int perSecond;
    /** 高 32 位是秒，低 32 位是这一秒里已放行的次数 */
    private final AtomicLong window = new AtomicLong();

    public LoadLimiter(int perSecond) {
        this.perSecond = perSecond;
    }

    public boolean tryAcquire() {
        long second = System.nanoTime() / 1_000_000_000L;
        while (true) {
            long w = window.get();
            long s = w >>> 32;
            int n = (int) w;
            long next = s == (second & 0xFFFFFFFFL) ? w + 1 : ((second & 0xFFFFFFFFL) << 32) | 1;
            if (s == (second & 0xFFFFFFFFL) && n >= perSecond) {
                return false;
            }
            if (window.compareAndSet(w, next)) {
                return true;
            }
        }
    }
}
