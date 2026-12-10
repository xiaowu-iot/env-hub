package io.github.xiaowuiot.env.access.crypto;

import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.access.state.DeviceStateTracker;
import io.github.xiaowuiot.env.access.store.Db;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 密钥到期提醒（附录 A.3：密钥 90 天有效）：每天检查一次当前密钥，到期前 {@code eh.hj212.key.remind-days} 天起
 * 每天发一次 KEY_EVENT（EXPIRING），设备状态里标出 key_expiring。不带密钥本身，只带到期时间。
 */
@Slf4j
public final class KeyExpiryReminder implements AutoCloseable {

    private final JdbcTemplate jdbc;
    private final DeviceStore store;
    private final DeviceStateTracker states;
    private final EventBus bus;
    private final Clock clock;
    private final Duration remind;
    private final ScheduledExecutorService scheduler;

    public KeyExpiryReminder(JdbcTemplate jdbc, DeviceStore store, DeviceStateTracker states, EventBus bus, Clock clock,
                             int remindDays) {
        this.jdbc = jdbc;
        this.store = store;
        this.states = states;
        this.bus = bus;
        this.clock = clock;
        this.remind = Duration.ofDays(Math.max(0, remindDays));
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "eh-key-reminder");
            t.setDaemon(true);
            return t;
        });
        // 启动一分钟后查一次，之后每天一次
        scheduler.scheduleWithFixedDelay(this::checkQuietly, 1, TimeUnit.DAYS.toMinutes(1), TimeUnit.MINUTES);
    }

    private void checkQuietly() {
        try {
            check();
        } catch (RuntimeException e) {
            log.warn("检查密钥到期失败：{}", e.toString());
        }
    }

    /**
     * 检查一次，返回进入提醒期的数采仪数量。
     */
    public int check() {
        Instant now = clock.instant();
        Instant until = now.plus(remind);
        int[] count = {0};
        jdbc.query("select d.id, d.mn, k.sk_create_time, k.expires_at from eh_dau_key k join eh_dau d on d.id = k.dau_id "
                + "where k.kind = 'CURRENT' and k.expires_at is not null and d.mn is not null", rs -> {
            long dauId = rs.getLong("id");
            Instant expiresAt = Db.time(rs, "expires_at");
            boolean expiring = !until.isBefore(expiresAt);
            states.markKeyExpiring(dauId, expiresAt, expiring);
            if (expiring) {
                count[0]++;
                bus.publish(new HubEvent.KeyEvent(store.resolve(rs.getString("mn")), HubEvent.KeyAction.EXPIRING,
                        rs.getString("sk_create_time"), expiresAt, now));
            }
        });
        if (count[0] > 0) {
            log.info("{} 台数采仪的密钥 {} 天内到期", count[0], remind.toDays());
        }
        states.flush();
        return count[0];
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
