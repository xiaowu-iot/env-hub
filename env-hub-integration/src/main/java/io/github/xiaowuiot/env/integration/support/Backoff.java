package io.github.xiaowuiot.env.integration.support;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

/**
 * 指数退避：第 n 次重试等 {@code initial × multiplier^(n-1)}，封顶 {@code max}，再加 ±jitter 的随机抖动。
 * <p>
 * 抖动是必须的：一个目标恢复时，积压在各处的重试如果按同样的节奏回来，会把刚恢复的对端再次打垮。
 *
 * @param initial    第一次重试前的等待
 * @param max        等待上限
 * @param multiplier 倍数，通常为 2
 * @param jitter     抖动比例 0~1，0.2 表示在 ±20% 内随机
 */
public record Backoff(Duration initial, Duration max, double multiplier, double jitter) {

    public Backoff {
        Objects.requireNonNull(initial, "initial");
        Objects.requireNonNull(max, "max");
        if (initial.isNegative() || max.compareTo(initial) < 0 || multiplier < 1 || jitter < 0 || jitter > 1) {
            throw new IllegalArgumentException("退避参数不合法：" + initial + " / " + max + " / " + multiplier + " / " + jitter);
        }
    }

    public static Backoff exponential(Duration initial, Duration max) {
        return new Backoff(initial, max, 2.0, 0.2);
    }

    /** 不带抖动，测试和需要确定节奏的地方用。 */
    public Backoff withoutJitter() {
        return new Backoff(initial, max, multiplier, 0);
    }

    /**
     * @param attempt 第几次重试，从 1 开始
     */
    public Duration delay(int attempt, RandomGenerator random) {
        long maxMillis = max.toMillis();
        // 指数部分先在 double 上算并封顶，避免大次数时溢出
        double base = Math.min(initial.toMillis() * Math.pow(multiplier, Math.max(0, attempt - 1)), maxMillis);
        double spread = base * jitter;
        double value = spread == 0 ? base : base - spread + random.nextDouble() * 2 * spread;
        return Duration.ofMillis(Math.clamp((long) value, 0L, maxMillis));
    }

    public Duration delay(int attempt) {
        return delay(attempt, ThreadLocalRandom.current());
    }
}
