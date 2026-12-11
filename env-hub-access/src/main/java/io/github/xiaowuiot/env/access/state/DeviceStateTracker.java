package io.github.xiaowuiot.env.access.state;

import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.Db;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.KeyVault;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 设备状态（{@code eh_device_state}）和上下线记录（{@code eh_online_log}）：订阅总线上的会话、数据、密钥事件，
 * 状态先在内存里更新，每 {@value #FLUSH_SECONDS} 秒把有变化的写一次库（数据每条都来，不能每条写库）；
 * 上下线记录随事件立即写。
 * <p>
 * 启动时把所有设备置为离线、关掉没结束的上线记录（单个接入节点的约定；多接入节点时由集群实现汇总）。
 */
@Slf4j
public final class DeviceStateTracker implements AutoCloseable {

    static final int FLUSH_SECONDS = 5;
    /** 多久按接入层的真实连接数校正一次在线状态 */
    static final int RECONCILE_SECONDS = 60;

    /** 一台数采仪的状态，只在本类的锁里改。 */
    private static final class State {
        final long dauId;
        boolean online;
        int connections;
        Instant lastSeen;
        Instant connectedAt;
        String remoteAddr;
        String version;
        boolean encrypted;
        Instant lastRtd;
        Instant lastMinute;
        Instant lastHour;
        Instant lastDay;
        Instant keyExpiresAt;
        boolean keyExpiring;
        Instant decryptFailedAt;
        /** 最近一次 DataTime 超出合理范围（时钟异常）的收到时间和那个 DataTime */
        Instant clockAnomalyAt;
        String clockAnomalyValue;
        boolean dirty;

        State(long dauId) {
            this.dauId = dauId;
        }
    }

    private final JdbcTemplate jdbc;
    private final AsyncWriter writer;
    private final KeyVault vault;
    private final Clock clock;
    private final Duration remind;
    private final Map<Long, State> states = new HashMap<>();
    private final ScheduledExecutorService scheduler;
    private final EventBus.Subscription subscription;
    private volatile java.util.function.Supplier<Map<Long, Integer>> live;

    public DeviceStateTracker(JdbcTemplate jdbc, AsyncWriter writer, EventBus bus, KeyVault vault, Clock clock,
                              Duration remind) {
        this.jdbc = jdbc;
        this.writer = writer;
        this.vault = vault;
        this.clock = clock;
        this.remind = remind;
        resetOnStartup();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "eh-device-state");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::flush, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(this::reconcileQuietly, RECONCILE_SECONDS, RECONCILE_SECONDS, TimeUnit.SECONDS);
        this.subscription = bus.subscribe(EventBus.Spec.of("device-state", EventType.SESSION_ONLINE,
                EventType.SESSION_OFFLINE, EventType.DATA_RTD, EventType.DATA_STAT, EventType.DATA_OTHER,
                EventType.SITE_INFO, EventType.KEY_EVENT).capacity(65_536), this::onEvent);
    }

    private void resetOnStartup() {
        try {
            Instant now = clock.instant();
            jdbc.update("update eh_device_state set online = false, connection_count = 0, updated_at = ? where online = true",
                    Db.toDb(now));
            jdbc.update("update eh_online_log set offline_at = ?, reason = ? where offline_at is null",
                    Db.toDb(now), "服务重启");
        } catch (RuntimeException e) {
            log.warn("重置设备在线状态失败：{}", e.toString());
        }
    }

    void onEvent(HubEvent event) {
        DeviceRef ref = event.device();
        if (ref == null || ref.dauId() == null) {
            return;
        }
        long dauId = ref.dauId();
        Instant at = event.occurredAt();
        switch (event) {
            case HubEvent.SessionOnline on -> {
                Instant keyExpires = vault.info(ref.mn()).map(KeyVault.KeyInfo::expiresAt).orElse(null);
                update(dauId, s -> {
                    s.connections++;
                    s.online = true;
                    s.connectedAt = s.connections == 1 || s.connectedAt == null ? at : s.connectedAt;
                    s.remoteAddr = on.session().remoteAddress();
                    s.version = on.session().protocolVersion();
                    s.encrypted = on.session().encrypted();
                    s.lastSeen = at;
                    s.keyExpiresAt = keyExpires;
                    s.keyExpiring = expiring(keyExpires);
                });
                flush();
                writer.submit("记录上线", () -> jdbc.update("insert into eh_online_log (id, dau_id, connection_id, "
                                + "remote_addr, online_at) values (?, ?, ?, ?, ?)", Ids.next(), dauId,
                        on.session().connectionId(), Db.cut(on.session().remoteAddress(), 64), Db.toDb(at)));
            }
            case HubEvent.SessionOffline off -> {
                update(dauId, s -> {
                    s.connections = Math.max(0, s.connections - 1);
                    s.online = s.connections > 0;
                });
                flush();
                writer.submit("记录下线", () -> jdbc.update("update eh_online_log set offline_at = ?, reason = ? "
                                + "where dau_id = ? and connection_id = ? and offline_at is null", Db.toDb(at),
                        Db.cut(off.reason(), 128), dauId, off.connectionId()));
            }
            case HubEvent.RtdReported r -> update(dauId, s -> {
                s.lastSeen = at;
                s.lastRtd = at;
                s.version = r.version();
            });
            case HubEvent.StatReported st -> update(dauId, s -> {
                s.lastSeen = at;
                switch (st.period()) {
                    case MINUTE -> s.lastMinute = at;
                    case HOUR -> s.lastHour = at;
                    case DAY -> s.lastDay = at;
                }
            });
            case HubEvent.KeyEvent k -> update(dauId, s -> {
                s.lastSeen = at;
                if (k.action() == HubEvent.KeyAction.ROTATED) {
                    s.keyExpiresAt = k.expiresAt();
                    s.keyExpiring = expiring(k.expiresAt());
                } else if (k.action() == HubEvent.KeyAction.EXPIRING) {
                    s.keyExpiresAt = k.expiresAt();
                    s.keyExpiring = true;
                } else if (k.action() == HubEvent.KeyAction.DECRYPT_FAILED) {
                    s.decryptFailedAt = at;
                }
            });
            default -> update(dauId, s -> s.lastSeen = at);
        }
    }

    private boolean expiring(Instant expiresAt) {
        return expiresAt != null && !clock.instant().plus(remind).isBefore(expiresAt);
    }

    private void update(long dauId, java.util.function.Consumer<State> change) {
        synchronized (states) {
            State s = states.computeIfAbsent(dauId, State::new);
            change.accept(s);
            s.dirty = true;
        }
    }

    /** 密钥到期提醒标记（{@link io.github.xiaowuiot.env.access.crypto.KeyExpiryReminder} 每天算一次）。 */
    public void markKeyExpiring(long dauId, Instant expiresAt, boolean expiring) {
        update(dauId, s -> {
            s.keyExpiresAt = expiresAt;
            s.keyExpiring = expiring;
        });
    }

    /**
     * 这台的上行数据 DataTime 超出合理范围（现场机时钟异常），数据没有入库：设备状态里记下时间和那个 DataTime，
     * 诊断据此提示校时。在 IO 线程上调用，只改内存。
     */
    public void clockAnomaly(long dauId, String dataTime, Instant at) {
        update(dauId, s -> {
            s.clockAnomalyAt = at;
            s.clockAnomalyValue = dataTime;
        });
    }

    /**
     * 接上接入层的真实连接数（数采仪 ID → 连接数）。上下线按事件加减，事件走有界队列、满了会丢：丢了下线事件的话
     * 这台就一直显示在线、连接数偏大。定时按真实连接数校正一次。
     */
    public void liveConnections(java.util.function.Supplier<Map<Long, Integer>> live) {
        this.live = live;
    }

    private void reconcileQuietly() {
        try {
            reconcile();
        } catch (RuntimeException e) {
            log.warn("校正设备在线状态失败：{}", e.toString());
        }
    }

    /** 按真实连接数校正在线状态和连接数；从在线校正成离线的，把没结束的上线记录关掉。 */
    public void reconcile() {
        java.util.function.Supplier<Map<Long, Integer>> source = live;
        if (source == null) {
            return;
        }
        Map<Long, Integer> actual = source.get();
        List<Long> wentOffline = new ArrayList<>();
        Instant now = clock.instant();
        synchronized (states) {
            for (State s : states.values()) {
                int n = actual.getOrDefault(s.dauId, 0);
                if (s.connections != n || s.online != (n > 0)) {
                    if (s.online && n == 0) {
                        wentOffline.add(s.dauId);
                    }
                    log.info("数采仪 {} 的连接数按实际校正：{} → {}", s.dauId, s.connections, n);
                    s.connections = n;
                    s.online = n > 0;
                    s.dirty = true;
                }
            }
            for (Map.Entry<Long, Integer> e : actual.entrySet()) {
                if (e.getValue() > 0 && !states.containsKey(e.getKey())) {
                    State s = new State(e.getKey());
                    s.connections = e.getValue();
                    s.online = true;
                    s.lastSeen = now;
                    s.dirty = true;
                    states.put(e.getKey(), s);
                }
            }
        }
        for (Long dauId : wentOffline) {
            writer.submit("校正上线记录", () -> jdbc.update("update eh_online_log set offline_at = ?, reason = ? "
                    + "where dau_id = ? and offline_at is null", Db.toDb(now), "连接已断开（校正）", dauId));
        }
        flush();
    }

    /** 把有变化的状态写库。 */

    public void flush() {
        List<State> dirty = new ArrayList<>();
        synchronized (states) {
            for (State s : states.values()) {
                if (s.dirty) {
                    State copy = new State(s.dauId);
                    copy.online = s.online;
                    copy.connections = s.connections;
                    copy.lastSeen = s.lastSeen;
                    copy.connectedAt = s.connectedAt;
                    copy.remoteAddr = s.remoteAddr;
                    copy.version = s.version;
                    copy.encrypted = s.encrypted;
                    copy.lastRtd = s.lastRtd;
                    copy.lastMinute = s.lastMinute;
                    copy.lastHour = s.lastHour;
                    copy.lastDay = s.lastDay;
                    copy.keyExpiresAt = s.keyExpiresAt;
                    copy.keyExpiring = s.keyExpiring;
                    copy.decryptFailedAt = s.decryptFailedAt;
                    copy.clockAnomalyAt = s.clockAnomalyAt;
                    copy.clockAnomalyValue = s.clockAnomalyValue;
                    dirty.add(copy);
                    s.dirty = false;
                }
            }
            if (dirty.isEmpty()) {
                return;
            }
            // 在锁里排进写库队列（只是入队，不等数据库）：定时任务和上下线事件同时 flush 时，入队顺序和取快照的顺序一致，
            // 先取的旧快照不会排到新快照后面、把库里的状态改回去（比如设备已下线，库里还是在线）
            submit(dirty);
        }
    }

    private void submit(List<State> dirty) {
        writer.submit("写设备状态", () -> {
            Instant now = clock.instant();
            for (State s : dirty) {
                Object[] args = {s.online, Db.toDb(s.lastSeen), Db.toDb(s.connectedAt), Db.cut(s.remoteAddr, 64),
                        s.connections, s.version, s.encrypted, Db.toDb(s.lastRtd), Db.toDb(s.lastMinute),
                        Db.toDb(s.lastHour), Db.toDb(s.lastDay), Db.toDb(s.keyExpiresAt), s.keyExpiring,
                        Db.toDb(s.decryptFailedAt), Db.toDb(s.clockAnomalyAt), Db.cut(s.clockAnomalyValue, 32),
                        Db.toDb(now), s.dauId};
                int n = jdbc.update("update eh_device_state set online = ?, last_seen = coalesce(?, last_seen), "
                        + "connected_at = coalesce(?, connected_at), remote_addr = coalesce(?, remote_addr), "
                        + "connection_count = ?, protocol_version = coalesce(?, protocol_version), encrypted = ?, "
                        + "last_rtd_at = coalesce(?, last_rtd_at), last_minute_at = coalesce(?, last_minute_at), "
                        + "last_hour_at = coalesce(?, last_hour_at), last_day_at = coalesce(?, last_day_at), "
                        + "key_expires_at = coalesce(?, key_expires_at), key_expiring = ?, "
                        + "decrypt_failed_at = coalesce(?, decrypt_failed_at), "
                        + "clock_anomaly_at = coalesce(?, clock_anomaly_at), clock_anomaly_value = coalesce(?, clock_anomaly_value), "
                        + "updated_at = ? "
                        + "where dau_id = ?", args);
                if (n == 0) {
                    // 只给还在台账里的数采仪建状态行：删除数采仪时平台删了状态行，这里不能再写回去
                    Object[] insertArgs = java.util.Arrays.copyOf(args, args.length + 1);
                    insertArgs[args.length] = s.dauId;
                    int inserted = jdbc.update("insert into eh_device_state (online, last_seen, connected_at, "
                            + "remote_addr, connection_count, protocol_version, encrypted, last_rtd_at, last_minute_at, "
                            + "last_hour_at, last_day_at, key_expires_at, key_expiring, decrypt_failed_at, clock_anomaly_at, "
                            + "clock_anomaly_value, updated_at, dau_id) "
                            + "select ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? from eh_dau where id = ?",
                            insertArgs);
                    if (inserted == 0) {
                        forget(s.dauId);
                    }
                }
            }
        });
    }

    /** 数采仪已经删了：内存里的状态也丢掉（之后又有变化的不丢，下次写库时再判断）。 */
    private void forget(long dauId) {
        synchronized (states) {
            State s = states.get(dauId);
            if (s != null && !s.dirty) {
                states.remove(dauId);
            }
        }
    }

    @Override
    public void close() {
        subscription.close();
        scheduler.shutdownNow();
        flush();
    }
}
