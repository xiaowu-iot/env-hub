package io.github.xiaowuiot.env.integration.forward;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 请求编码 QN：yyyyMMddHHmmssSSS（协议时区，北京时间）。同一毫秒里要多个时往后顺延 1 毫秒，保证进程内不重复：
 * 上级按 MN + QN 回 9014，重复了就对不上是哪一条。
 */
public final class QnGenerator implements Supplier<String> {

    private static final DateTimeFormatter QN = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    private final Clock clock;
    private final ZoneId zone;
    private final AtomicLong last = new AtomicLong();

    public QnGenerator(Clock clock, ZoneId zone) {
        this.clock = clock;
        this.zone = zone;
    }

    @Override
    public String get() {
        long now = clock.millis();
        long t = last.updateAndGet(prev -> Math.max(prev + 1, now));
        return QN.format(Instant.ofEpochMilli(t).atZone(zone));
    }
}
