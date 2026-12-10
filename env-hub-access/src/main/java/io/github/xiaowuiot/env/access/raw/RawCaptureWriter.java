package io.github.xiaowuiot.env.access.raw;

import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.Db;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 临时抓包：平台在 {@code eh_raw_capture} 建抓包任务，这里每几秒读一次进行中的任务，把对应数采仪收发的报文写进
 * {@code eh_raw_frame}（到结束时间或条数上限为止）。抓到的报文默认 24 小时后清理。
 */
@Slf4j
public final class RawCaptureWriter implements AutoCloseable {

    static final Duration REFRESH = Duration.ofSeconds(5);

    private record Capture(long id, Instant endsAt, int maxFrames, AtomicInteger count) {
    }

    private final JdbcTemplate jdbc;
    private final AsyncWriter writer;
    private final Clock clock;
    private final Duration retention;
    private volatile Map<String, Capture> active = Map.of();
    private final ScheduledExecutorService scheduler;

    public RawCaptureWriter(JdbcTemplate jdbc, AsyncWriter writer, Clock clock, Duration retention) {
        this.jdbc = jdbc;
        this.writer = writer;
        this.clock = clock;
        this.retention = retention;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "eh-raw-capture");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::refreshQuietly, 0, REFRESH.toSeconds(), TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(this::cleanupQuietly, 1, 60, TimeUnit.MINUTES);
    }

    /** 抓包任务有变化（平台刚建了一个）：马上重新读一次。 */
    public void refreshSoon() {
        scheduler.execute(this::refreshQuietly);
    }

    public boolean capturing(String mn) {
        Capture c = active.get(mn);
        return c != null && clock.instant().isBefore(c.endsAt()) && c.count().get() < c.maxFrames();
    }

    public void record(String mn, FrameMonitor.Frame f) {
        Capture c = active.get(mn);
        if (c == null || !clock.instant().isBefore(c.endsAt()) || c.count().incrementAndGet() > c.maxFrames()) {
            return;
        }
        writer.submit("写抓包报文", () -> {
            jdbc.update("insert into eh_raw_frame (id, capture_id, direction, frame, cn, crc_ok, decrypted, decrypt_failed, "
                            + "received_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)", Ids.next(), c.id(), f.direction(), f.frame(),
                    f.cn(), f.crcOk(), f.decrypted(), f.decryptFailed(), Db.toDb(f.time()));
            jdbc.update("update eh_raw_capture set frame_count = frame_count + 1 where id = ?", c.id());
        });
    }

    private void refreshQuietly() {
        try {
            Map<String, Capture> next = new HashMap<>();
            jdbc.query("select id, mn, ends_at, max_frames, frame_count from eh_raw_capture where ends_at > ?",
                    rs -> {
                        Capture old = active.get(rs.getString("mn"));
                        long id = rs.getLong("id");
                        AtomicInteger count = old != null && old.id() == id ? old.count()
                                : new AtomicInteger(rs.getInt("frame_count"));
                        next.put(rs.getString("mn"), new Capture(id, Db.time(rs, "ends_at"), rs.getInt("max_frames"),
                                count));
                    }, Db.toDb(clock.instant()));
            active = next;
        } catch (RuntimeException e) {
            log.warn("读取抓包任务失败：{}", e.toString());
        }
    }

    private void cleanupQuietly() {
        try {
            Instant before = clock.instant().minus(retention);
            int frames = jdbc.update("delete from eh_raw_frame where capture_id in "
                    + "(select id from eh_raw_capture where ends_at < ?)", Db.toDb(before));
            int captures = jdbc.update("delete from eh_raw_capture where ends_at < ?", Db.toDb(before));
            if (captures > 0) {
                log.info("清理过期抓包 {} 个、报文 {} 条", captures, frames);
            }
        } catch (RuntimeException e) {
            log.warn("清理过期抓包失败：{}", e.toString());
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
