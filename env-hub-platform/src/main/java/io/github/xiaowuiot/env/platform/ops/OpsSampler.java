package io.github.xiaowuiot.env.platform.ops;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 每 10 秒采一次平台运行指标，内存里留最近 24 小时（8640 个点，约 1 MB），给平台监控页面画曲线。
 * 累计型指标（报文数、字节数、推送数）换算成每秒速率；计数器被重置（比如模块重启）时那一个点记 0。
 * 只在本进程内存里，重启后从头开始——要长期留存请用 Prometheus 抓 /actuator 的指标。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class OpsSampler {

    static final Duration INTERVAL = Duration.ofSeconds(10);
    static final int CAPACITY = (int) (Duration.ofHours(24).toSeconds() / INTERVAL.toSeconds());

    /**
     * 一个采样点。速率都是「每秒」。
     *
     * @param cpuProcess  本进程 CPU 占用 0~1，取不到为 -1
     * @param cpuSystem   整机 CPU 占用 0~1，取不到为 -1
     * @param connections 数采仪 TCP 连接数（含未通过校验的）
     * @param sessions    在线会话数（已鉴权）
     * @param pushFailed  推送失败速率（含进死信）
     */
    public record Sample(Instant t, double cpuProcess, double cpuSystem, long heapUsed, long heapMax, int threads,
                         int connections, int sessions, double messagesIn, double messagesOut, double bytesIn,
                         double bytesOut, double pushed, double pushFailed) {
    }

    private final OpsMetrics metrics;
    private final Clock clock;
    private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
    private final ReentrantLock lock = new ReentrantLock();
    private final Sample[] ring = new Sample[CAPACITY];
    private int head;
    private int size;
    private Counters last;

    /** 上一次采样时的累计值，用来算速率。 */
    private record Counters(Instant t, double messagesIn, double messagesOut, double bytesIn, double bytesOut,
                            double pushed, double pushFailed) {
    }

    public OpsSampler(MeterRegistry registry, Clock clock) {
        this.metrics = new OpsMetrics(registry);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "PT10S", initialDelayString = "PT5S")
    void sample() {
        Instant now = clock.instant();
        Counters current = new Counters(now,
                metrics.sum("eh.access.messages", "direction", "up"),
                metrics.sum("eh.access.messages", "direction", "down"),
                metrics.sum("eh.access.bytes", "direction", "in"),
                metrics.sum("eh.access.bytes", "direction", "out"),
                metrics.sum("eh.push.messages", "result", "success"),
                metrics.sum("eh.push.messages", "result", "failure") + metrics.sum("eh.push.messages", "result", "dead"));
        Counters prev = last;
        last = current;
        if (prev == null) {
            return;
        }
        double seconds = Math.max(1, Duration.between(prev.t(), now).toMillis() / 1000.0);
        var heap = memory.getHeapMemoryUsage();
        HostStats host = HostStats.read();
        add(new Sample(now, host.processCpu(), host.systemCpu(), heap.getUsed(), heap.getMax(),
                ManagementFactory.getThreadMXBean().getThreadCount(),
                (int) metrics.sum("eh.access.connections"), (int) metrics.sum("eh.access.sessions"),
                rate(prev.messagesIn(), current.messagesIn(), seconds),
                rate(prev.messagesOut(), current.messagesOut(), seconds),
                rate(prev.bytesIn(), current.bytesIn(), seconds),
                rate(prev.bytesOut(), current.bytesOut(), seconds),
                rate(prev.pushed(), current.pushed(), seconds),
                rate(prev.pushFailed(), current.pushFailed(), seconds)));
    }

    static double rate(double before, double after, double seconds) {
        double delta = after - before;
        return delta < 0 ? 0 : delta / seconds;
    }

    void add(Sample s) {
        lock.lock();
        try {
            ring[head] = s;
            head = (head + 1) % CAPACITY;
            size = Math.min(size + 1, CAPACITY);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 最近一段时间的采样点，按时间升序。点太多时等间隔抽取，最多 maxPoints 个（曲线够用，接口也轻）。
     */
    public List<Sample> recent(Duration window, int maxPoints) {
        Instant from = clock.instant().minus(window);
        List<Sample> all = new ArrayList<>();
        lock.lock();
        try {
            for (int i = 0; i < size; i++) {
                Sample s = ring[(head - size + i + CAPACITY) % CAPACITY];
                if (!s.t().isBefore(from)) {
                    all.add(s);
                }
            }
        } finally {
            lock.unlock();
        }
        if (all.size() <= maxPoints) {
            return all;
        }
        double step = (double) all.size() / maxPoints;
        List<Sample> out = new ArrayList<>(maxPoints);
        for (int i = 0; i < maxPoints; i++) {
            out.add(all.get((int) (i * step)));
        }
        // 最后一个点总是带上，曲线末端就是当前值
        out.set(out.size() - 1, all.getLast());
        return out;
    }
}
