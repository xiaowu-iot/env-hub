package io.github.xiaowuiot.env.integration.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 按目标的熔断器。
 * <pre>
 * CLOSED ──连续失败 threshold 次──▶ OPEN ──暂停期满──▶ HALF_OPEN（只放一个探测请求）
 *    ▲                                ▲                     │
 *    └──────────── 探测成功 ───────────┼─────────────────────┘
 *                                     └──── 探测失败（暂停时长翻倍，封顶 maxOpen）
 * </pre>
 * 熔断不是为了保护对端，而是为了不让一个坏目标占着投递线程反复超时，同时给退避一个统一的节奏。
 * 时钟可注入，测试里不用真的等。
 */
public final class CircuitBreaker {

    public enum State {CLOSED, OPEN, HALF_OPEN}

    /**
     * @param state               当前状态
     * @param consecutiveFailures 连续失败次数
     * @param openUntil           OPEN 状态下暂停到什么时候
     */
    public record Snapshot(State state, int consecutiveFailures, Instant openUntil) {
    }

    private final int failureThreshold;
    private final Duration baseOpen;
    private final Duration maxOpen;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();

    private State state = State.CLOSED;
    private int consecutiveFailures;
    private int openedTimes;
    private Instant openUntil = Instant.EPOCH;
    private boolean probing;

    public CircuitBreaker(int failureThreshold, Duration baseOpen, Duration maxOpen, Clock clock) {
        if (failureThreshold < 1) {
            throw new IllegalArgumentException("熔断阈值至少为 1");
        }
        this.failureThreshold = failureThreshold;
        this.baseOpen = baseOpen;
        this.maxOpen = maxOpen.compareTo(baseOpen) < 0 ? baseOpen : maxOpen;
        this.clock = clock;
    }

    /** 现在能不能发。HALF_OPEN 下只放行一个探测，结果回来之前其他请求都等着。 */
    public boolean tryAcquire() {
        lock.lock();
        try {
            return switch (state) {
                case CLOSED -> true;
                case OPEN -> {
                    if (clock.instant().isBefore(openUntil)) {
                        yield false;
                    }
                    state = State.HALF_OPEN;
                    probing = true;
                    yield true;
                }
                case HALF_OPEN -> {
                    if (probing) {
                        yield false;
                    }
                    probing = true;
                    yield true;
                }
            };
        } finally {
            lock.unlock();
        }
    }

    public void onSuccess() {
        lock.lock();
        try {
            state = State.CLOSED;
            consecutiveFailures = 0;
            openedTimes = 0;
            probing = false;
        } finally {
            lock.unlock();
        }
    }

    public void onFailure() {
        lock.lock();
        try {
            consecutiveFailures++;
            probing = false;
            if (state == State.HALF_OPEN || consecutiveFailures >= failureThreshold) {
                open();
            }
        } finally {
            lock.unlock();
        }
    }

    /** OPEN 状态下还要等多久；其他状态为 0。 */
    public Duration remainingOpen() {
        lock.lock();
        try {
            if (state != State.OPEN) {
                return Duration.ZERO;
            }
            Duration d = Duration.between(clock.instant(), openUntil);
            return d.isNegative() ? Duration.ZERO : d;
        } finally {
            lock.unlock();
        }
    }

    public State state() {
        lock.lock();
        try {
            return state;
        } finally {
            lock.unlock();
        }
    }

    public Snapshot snapshot() {
        lock.lock();
        try {
            return new Snapshot(state, consecutiveFailures, state == State.OPEN ? openUntil : null);
        } finally {
            lock.unlock();
        }
    }

    private void open() {
        openedTimes++;
        // 每次重新熔断暂停时长翻倍：对端长时间故障时，探测越来越稀
        long factor = 1L << Math.min(openedTimes - 1, 20);
        long millis = Math.min(baseOpen.toMillis() * factor, maxOpen.toMillis());
        openUntil = clock.instant().plusMillis(millis);
        state = State.OPEN;
    }
}
