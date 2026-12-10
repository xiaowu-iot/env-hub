package io.github.xiaowuiot.env.integration.openapi;

import java.util.concurrent.locks.ReentrantLock;

/**
 * 令牌桶：容量为每分钟请求数，按毫秒匀速补充，允许短时突发、长期不超限。
 */
final class RateLimiter {

    private final ReentrantLock lock = new ReentrantLock();
    private final int perMinute;
    private double tokens;
    private long lastMillis;

    RateLimiter(int perMinute, long nowMillis) {
        this.perMinute = perMinute;
        this.tokens = perMinute;
        this.lastMillis = nowMillis;
    }

    int perMinute() {
        return perMinute;
    }

    boolean tryAcquire(long nowMillis) {
        lock.lock();
        try {
            long elapsed = Math.max(0, nowMillis - lastMillis);
            tokens = Math.min(perMinute, tokens + elapsed * perMinute / 60_000.0);
            lastMillis = Math.max(lastMillis, nowMillis);
            if (tokens >= 1) {
                tokens -= 1;
                return true;
            }
            return false;
        } finally {
            lock.unlock();
        }
    }
}
