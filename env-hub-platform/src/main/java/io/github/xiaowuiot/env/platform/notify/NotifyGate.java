package io.github.xiaowuiot.env.platform.notify;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 发不发的闸门（纯逻辑）：免打扰时段、同一数采仪同类型限频。
 * <p>
 * 限频记录放在有界缓存里（一天没再报的自动淘汰），设备多也不会无限增长；判断和登记是一次原子操作，并发时不会重复放行。
 */
public final class NotifyGate {

    private final Cache<String, Instant> lastSent = Caffeine.newBuilder()
            .maximumSize(200_000).expireAfterWrite(Duration.ofDays(1)).build();

    /** 是否在免打扰时段内；起止相同或没设表示不免打扰，起点大于终点表示跨午夜（22:00~07:00）。 */
    public static boolean quiet(LocalTime start, LocalTime end, LocalTime now) {
        if (start == null || end == null || start.equals(end)) {
            return false;
        }
        return start.isBefore(end) ? !now.isBefore(start) && now.isBefore(end)
                : !now.isBefore(start) || now.isBefore(end);
    }

    /**
     * 限频：同一个键在窗口内只放行第一次。窗口为 0 不限频。
     *
     * @return true 放行（并记下这次）
     */
    public boolean tryAcquire(String key, Duration window, Instant now) {
        if (window == null || window.isZero() || window.isNegative()) {
            return true;
        }
        AtomicBoolean allowed = new AtomicBoolean();
        lastSent.asMap().compute(key, (k, last) -> {
            if (last == null || !now.isBefore(last.plus(window))) {
                allowed.set(true);
                return now;
            }
            return last;
        });
        return allowed.get();
    }

    public void clear() {
        lastSent.invalidateAll();
    }
}
