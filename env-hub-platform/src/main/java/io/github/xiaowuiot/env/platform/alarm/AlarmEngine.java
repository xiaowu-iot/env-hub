package io.github.xiaowuiot.env.platform.alarm;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.model.AlarmInfo;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.core.ops.LinkStatusProvider;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.lease.Leases;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 报警引擎：订阅总线（实时、统计数据、密钥事件、上线），按规则簿判断；另有定时检查（离线、密钥到期、转发中断、缺数）。
 * 产生 / 恢复 / 关闭时在总线上发 {@code ALARM_*}（通知、推送靠它），记录异步批量落库。
 * <p>
 * 不阻塞总线：订阅者有自己的有界队列和消费线程，按 MN 分区，同一数采仪严格有序；判断全在内存
 * （规则编译缓存、站点限值短时缓存、未关闭的报警常驻内存），写库只入队。
 * <p>
 * 去重：同一规则 + 对象（数采仪 + 因子，或转发链路）没关闭的只有一条，再触发就累计次数、更新最近值；
 * 回到正常记恢复时间，状态不自动关（处置到确认 / 关闭），规则参数 autoClose 打开时恢复即关闭。
 * <p>
 * 不进报警判断：补传数据（RF=1）、平台补采回来的数据、停运 / 维护 / 校准 / 故障标记的数据。
 * <p>
 * 多个平台节点时只有持有租约（{@link Leases#ALARM}）的节点判断，其他节点收到事件直接丢掉、定时检查不跑。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class AlarmEngine implements SmartLifecycle {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<RuleType> DATA_TYPES = EnumSet.of(RuleType.OVER_LIMIT, RuleType.FLAG_ABNORMAL,
            RuleType.CONSTANT, RuleType.JUMP);
    private static final String DEVICE_SQL = """
            select d.id, d.mn, d.site_id, s.org_id, s.name site_name, d.created_at, st.online, st.last_seen,
                st.connected_at, st.last_rtd_at, st.last_minute_at, st.last_hour_at, st.key_expires_at
            from eh_dau d left join eh_site s on s.id = d.site_id left join eh_device_state st on st.dau_id = d.id
            where d.status = 'ACTIVE'""";

    private final EventBus bus;
    private final RuleBook ruleBook;
    private final DauCatalog daus;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<LinkStatusProvider> links;
    private final AlarmProperties props;
    private final Clock clock;
    private final ZoneId zone;
    private final AlarmStore store;
    private final Leases leases;
    private final ObjectProvider<AlarmRecoveryListener> recoveryListeners;
    /** 没关闭的报警：键 → 报警 */
    private final Map<String, OpenAlarm> open = new ConcurrentHashMap<>();
    /** 报警 ID → 键 */
    private final Map<Long, String> keysById = new ConcurrentHashMap<>();
    /** 数据类规则的判断记忆：规则|数采仪|因子 */
    private final Map<String, DataJudge.Series> series = new ConcurrentHashMap<>();
    /** 转发链路第一次看到断开的时间（链路自己不给时间时用） */
    private final Map<String, Instant> downSince = new ConcurrentHashMap<>();
    private final Cache<Long, Map<String, DataJudge.Limit>> limits = Caffeine.newBuilder().maximumSize(50_000)
            .expireAfterWrite(Duration.ofSeconds(30)).build();
    private volatile Instant missingCheckedAt = Instant.EPOCH;
    private volatile EventBus.Subscription subscription;
    private volatile ScheduledExecutorService ticker;
    private volatile boolean running;
    /** 租约回调登记过没有：停止后再启动时不重复登记 */
    private boolean leaseRegistered;

    public AlarmEngine(EventBus bus, RuleBook ruleBook, DauCatalog daus, JdbcTemplate jdbc, TransactionTemplate tx,
                       ObjectProvider<LinkStatusProvider> links, AlarmProperties props, Clock clock, ZoneId zone,
                       Leases leases, ObjectProvider<AlarmRecoveryListener> recoveryListeners) {
        this.bus = bus;
        this.ruleBook = ruleBook;
        this.daus = daus;
        this.jdbc = jdbc;
        this.links = links;
        this.props = props;
        this.clock = clock;
        this.zone = zone;
        this.store = new AlarmStore(jdbc, tx, props.getWriteQueueCapacity());
        this.leases = leases;
        this.recoveryListeners = recoveryListeners;
        store.onClosedElsewhere(this::closedElsewhere);
    }

    /** 本节点现在是不是在跑报警判断（多个平台节点时只有持有租约的那个跑）。 */
    public boolean active() {
        return leases.holds(Leases.ALARM);
    }

    public AlarmStore store() {
        return store;
    }

    public int openCount() {
        return open.size();
    }

    // ======================= 总线事件 =======================

    void onBatch(List<HubEvent> events) {
        if (!active()) {
            // 别的平台节点在跑报警，这里不判断
            return;
        }
        for (HubEvent e : events) {
            try {
                onEvent(e);
            } catch (RuntimeException ex) {
                // 一条坏数据不影响同批的其他事件
                log.warn("报警判断出错 {} {}：{}", e.device() == null ? null : e.device().mn(), e.type(), ex.toString());
            }
        }
    }

    void onEvent(HubEvent event) {
        DeviceRef ref = event.device();
        if (ref == null || ref.dauId() == null) {
            return;
        }
        switch (event) {
            case HubEvent.RtdReported e -> {
                recoverData(ref, e.occurredAt());
                if (!e.refill()) {
                    judgeData(ref, "RTD", e.version(), e.dataTime(), e.values(), e.occurredAt());
                }
            }
            case HubEvent.StatReported e -> {
                recoverData(ref, e.occurredAt());
                // 补传、补采回来的只入库不报；日数据不判断
                if (!e.refill() && !e.fetched() && e.commandId() == null && e.period() != HubEvent.Period.DAY) {
                    judgeData(ref, e.period().name(), e.version(), e.dataTime(), e.values(), e.occurredAt());
                }
            }
            case HubEvent.SessionOnline e -> {
                for (CompiledRule r : ruleBook.rules(RuleType.OFFLINE)) {
                    if ("CONNECTION".equals(r.params().text("basis"))) {
                        recover(key(r, ref.dauId(), null), e.occurredAt());
                    }
                }
            }
            case HubEvent.KeyEvent e -> onKey(ref, e);
            default -> {
            }
        }
    }

    /** 有数据进来：按「没数据」判断的离线报警恢复。 */
    private void recoverData(DeviceRef ref, Instant at) {
        for (CompiledRule r : ruleBook.rules(RuleType.OFFLINE)) {
            if ("DATA".equals(r.params().text("basis"))) {
                recover(key(r, ref.dauId(), null), at);
            }
        }
    }

    private void judgeData(DeviceRef ref, String period, String version, Instant dataTime,
                           Map<String, Map<String, String>> values, Instant at) {
        DauCatalog.DauInfo dau = daus.cached(ref.dauId()).orElse(null);
        if (dau == null || !dau.active() || dau.siteId() == null) {
            return;
        }
        String v = version != null ? version : dau.version();
        // 站点、组织以档案为准（事件里的可能是缓存里的旧值）
        DeviceRef device = new DeviceRef(ref.mn(), dau.id(), dau.siteId(), ref.siteName(), dau.orgId());
        Map<String, DataJudge.Limit> siteLimits = null;
        for (RuleType type : DATA_TYPES) {
            for (CompiledRule r : ruleBook.rules(type)) {
                if (!period.equals(r.params().text("period")) || !r.matches(dau.id(), dau.siteId(), dau.orgId())) {
                    continue;
                }
                if (siteLimits == null) {
                    siteLimits = limits(dau.siteId());
                }
                for (Map.Entry<String, Map<String, String>> f : values.entrySet()) {
                    // 只判断站点因子配置里启用的因子（状态参数、工况量不判断）
                    if (!siteLimits.containsKey(f.getKey())) {
                        continue;
                    }
                    String seriesKey = r.id() + "|" + dau.id() + "|" + f.getKey() + "|" + period;
                    DataJudge.Series s = series.computeIfAbsent(seriesKey, k -> new DataJudge.Series());
                    RuleParams p = r.params();
                    DataJudge.Result result = switch (type) {
                        case OVER_LIMIT -> DataJudge.overLimit(s, f.getValue(), period, v, siteLimits.get(f.getKey()),
                                p.text("direction"), p.integer("consecutive"));
                        case FLAG_ABNORMAL -> DataJudge.flagAbnormal(s, f.getValue(), v, p.integer("count"));
                        case CONSTANT -> DataJudge.constant(s, f.getValue(), period, v, p.integer("count"),
                                p.bool("ignoreZero"));
                        case JUMP -> DataJudge.jump(s, f.getValue(), period, v, p.decimal("percent"),
                                p.decimal("minBase"));
                        default -> DataJudge.Result.SKIP;
                    };
                    String key = key(r, dau.id(), f.getKey());
                    switch (result.outcome()) {
                        case HIT -> raise(r, device, f.getKey(), null, result.value(), result.limit(),
                                Messages.get("platform.alarm.detail.data", periodName(period), format(dataTime)), at);
                        case NORMAL -> recover(key, at);
                        case SKIP -> {
                        }
                    }
                }
            }
        }
    }

    private void onKey(DeviceRef ref, HubEvent.KeyEvent e) {
        List<CompiledRule> rules = ruleBook.rules(RuleType.KEY_EXPIRING);
        if (rules.isEmpty()) {
            return;
        }
        if (e.action() == HubEvent.KeyAction.EXPIRING || e.action() == HubEvent.KeyAction.ROTATED) {
            DauCatalog.DauInfo dau = daus.cached(ref.dauId()).orElse(null);
            if (dau == null || !dau.active()) {
                return;
            }
            DeviceRef device = new DeviceRef(ref.mn(), dau.id(), dau.siteId(), ref.siteName(), dau.orgId());
            for (CompiledRule r : rules) {
                if (r.matches(dau.id(), dau.siteId(), dau.orgId())) {
                    judgeKey(r, device, e.expiresAt(), e.occurredAt());
                }
            }
        }
    }

    private void judgeKey(CompiledRule r, DeviceRef device, Instant expiresAt, Instant at) {
        if (expiresAt == null) {
            return;
        }
        int days = r.params().integer("days");
        Instant now = clock.instant();
        if (!expiresAt.isAfter(now.plus(Duration.ofDays(days)))) {
            raise(r, device, null, null, format(expiresAt), String.valueOf(days),
                    Messages.get("platform.alarm.detail.key", format(expiresAt)), at);
        } else {
            recover(key(r, device.dauId(), null), at);
        }
    }

    // ======================= 定时检查 =======================

    /** 一台在用的数采仪和它的设备状态（定时检查用）。 */
    record DeviceRow(DeviceRef ref, Instant createdAt, boolean online, Instant lastSeen, Instant lastData,
                     Instant keyExpiresAt) {
    }

    /** 下次定时检查不管间隔、一定查缺数（测试用）。 */
    void checkMissingOnNextTick() {
        missingCheckedAt = Instant.EPOCH;
    }

    /** 离线、密钥到期、转发中断每次都查；缺数按 missingInterval。 */
    public void tick() {
        if (!active()) {
            return;
        }
        try {
            reconcile();
        } catch (RuntimeException e) {
            log.warn("核对报警状态失败：{}", e.toString());
        }
        Instant now = clock.instant();
        List<CompiledRule> offline = ruleBook.rules(RuleType.OFFLINE);
        List<CompiledRule> key = ruleBook.rules(RuleType.KEY_EXPIRING);
        List<CompiledRule> missing = ruleBook.rules(RuleType.MISSING);
        boolean checkMissing = !missing.isEmpty() && (!now.isBefore(missingCheckedAt.plus(props.getMissingInterval()))
                || now.isBefore(missingCheckedAt));
        List<DeviceRow> devices = offline.isEmpty() && key.isEmpty() && !checkMissing ? List.of() : devices();
        for (DeviceRow d : devices) {
            Long dauId = d.ref().dauId();
            for (CompiledRule r : offline) {
                if (r.matches(dauId, d.ref().siteId(), d.ref().orgId())) {
                    checkOffline(r, d, now);
                }
            }
            for (CompiledRule r : key) {
                if (r.matches(dauId, d.ref().siteId(), d.ref().orgId())) {
                    judgeKey(r, d.ref(), d.keyExpiresAt(), now);
                }
            }
        }
        checkForward(now);
        if (checkMissing) {
            missingCheckedAt = now;
            checkMissing(missing, devices, now);
        }
        cleanup();
    }

    private void checkOffline(CompiledRule r, DeviceRow d, Instant now) {
        int minutes = r.params().integer("minutes");
        boolean byData = "DATA".equals(r.params().text("basis"));
        Instant since = byData ? d.lastData() : d.lastSeen();
        if (since == null) {
            since = d.createdAt();
        }
        boolean down = byData ? since != null && !since.plus(Duration.ofMinutes(minutes)).isAfter(now)
                : !d.online() && since != null && !since.plus(Duration.ofMinutes(minutes)).isAfter(now);
        String key = key(r, d.ref().dauId(), null);
        if (down) {
            long gone = Duration.between(since, now).toMinutes();
            raise(r, d.ref(), null, null, String.valueOf(gone), String.valueOf(minutes),
                    Messages.get(byData ? "platform.alarm.detail.noData" : "platform.alarm.detail.offline",
                            format(since)), now);
        } else if (byData || d.online()) {
            recover(key, now);
        }
    }

    private void checkForward(Instant now) {
        // 转发链路是全平台的：只认顶级组织的规则（orgs 为空），子组织的规则不判断，免得链路名称和错误信息报到子组织下
        List<CompiledRule> rules = ruleBook.rules(RuleType.FORWARD_DOWN).stream()
                .filter(r -> r.global() && r.orgs() == null).toList();
        Set<String> seen = new HashSet<>();
        List<LinkStatus> all = new ArrayList<>();
        links.orderedStream().forEach(p -> {
            try {
                all.addAll(p.links());
            } catch (RuntimeException e) {
                log.debug("读取链路状态失败：{}", p.getClass().getSimpleName(), e);
            }
        });
        for (LinkStatus l : all) {
            if (!props.getForwardCategories().contains(l.category())) {
                continue;
            }
            String target = "link:" + l.category() + ":" + l.id();
            seen.add(target);
            // 部分连接断开（每台一条连接时只断了几台）同样算中断
            if (l.state() != LinkStatus.State.DOWN && l.state() != LinkStatus.State.DEGRADED) {
                downSince.remove(target);
                for (CompiledRule r : rules) {
                    recover(key(r, target), now);
                }
                continue;
            }
            Instant since = l.since() != null ? l.since() : downSince.computeIfAbsent(target, k -> now);
            for (CompiledRule r : rules) {
                int minutes = r.params().integer("minutes");
                if (!since.plus(Duration.ofMinutes(minutes)).isAfter(now)) {
                    String name = l.name() != null && !l.name().isBlank() ? l.name() : l.id();
                    DeviceRef ref = new DeviceRef("", null, null, name, r.ownerOrgId());
                    raise(r, ref, null, name, String.valueOf(Duration.between(since, now).toMinutes()),
                            String.valueOf(minutes), l.detail() != null && !l.detail().isBlank() ? l.detail()
                                    : Messages.get("platform.alarm.detail.forward", format(since)), now, target);
                }
            }
        }
        // 链路没了（目标删掉了）：它的报警算恢复
        downSince.keySet().retainAll(seen);
        for (OpenAlarm a : open.values()) {
            if (a.getType() == RuleType.FORWARD_DOWN && a.getRecoveredAt() == null) {
                String target = a.getKey().substring(a.getKey().indexOf('|') + 1);
                if (!seen.contains(target)) {
                    recover(a.getKey(), now);
                }
            }
        }
    }

    private void checkMissing(List<CompiledRule> rules, List<DeviceRow> devices, Instant now) {
        Map<Long, DeviceRow> byDau = new HashMap<>();
        devices.forEach(d -> byDau.put(d.ref().dauId(), d));
        Map<Integer, List<Object[]>> byWindow = new HashMap<>();
        for (CompiledRule r : rules) {
            int window = r.params().integer("windowHours");
            List<Object[]> rows = byWindow.computeIfAbsent(window, w -> missingRows(now, w));
            Set<String> active = new HashSet<>();
            int need = r.params().integer("hours");
            for (Object[] row : rows) {
                DeviceRow d = byDau.get((Long) row[0]);
                if (d == null || !r.matches(d.ref().dauId(), d.ref().siteId(), d.ref().orgId())) {
                    continue;
                }
                int count = (Integer) row[2];
                if (count < need) {
                    continue;
                }
                String factor = (String) row[1];
                active.add(key(r, d.ref().dauId(), factor));
                raise(r, d.ref(), factor, null, String.valueOf(count), String.valueOf(need),
                        Messages.get("platform.alarm.detail.missing", format((Instant) row[3]),
                                format((Instant) row[4]), count), now);
            }
            // 补上了（重算后不再是缺数）：恢复
            for (OpenAlarm a : open.values()) {
                if (a.getRuleId() != null && a.getRuleId() == r.id() && a.getRecoveredAt() == null
                        && !active.contains(a.getKey())) {
                    recover(a.getKey(), now);
                }
            }
        }
    }

    /** 最近 window 小时里每台数采仪每个因子的缺数小时数：[dauId, factor, count, first, last]。 */
    private List<Object[]> missingRows(Instant now, int windowHours) {
        Instant from = now.truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(windowHours));
        return jdbc.query("select dau_id, factor_code, count(*) n, min(hour_at) first_at, max(hour_at) last_at "
                        + "from eh_validity_hour where status = 'MISSING' and hour_at >= ? group by dau_id, factor_code",
                (rs, i) -> new Object[]{rs.getLong("dau_id"), rs.getString("factor_code"), rs.getInt("n"),
                        DbTimes.get(rs, "first_at"), DbTimes.get(rs, "last_at")}, DbTimes.toDb(from));
    }

    List<DeviceRow> devices() {
        return jdbc.query(DEVICE_SQL, (rs, i) -> deviceRow(rs));
    }

    private static DeviceRow deviceRow(ResultSet rs) throws SQLException {
        DeviceRef ref = new DeviceRef(rs.getString("mn"), rs.getLong("id"), rs.getObject("site_id", Long.class),
                rs.getString("site_name"), rs.getObject("org_id", Long.class));
        Instant lastData = latest(DbTimes.get(rs, "last_rtd_at"), DbTimes.get(rs, "last_minute_at"),
                DbTimes.get(rs, "last_hour_at"));
        return new DeviceRow(ref, DbTimes.get(rs, "created_at"), rs.getBoolean("online"),
                DbTimes.get(rs, "last_seen"), lastData, DbTimes.get(rs, "key_expires_at"));
    }

    private static Instant latest(Instant... times) {
        Instant out = null;
        for (Instant t : times) {
            if (t != null && (out == null || t.isAfter(out))) {
                out = t;
            }
        }
        return out;
    }

    /** 判断记忆里删掉的规则的部分。 */
    private void cleanup() {
        series.keySet().removeIf(k -> ruleBook.find(Long.parseLong(k.substring(0, k.indexOf('|')))).isEmpty());
    }

    // ======================= 产生 / 恢复 / 关闭 =======================

    static String key(CompiledRule r, Long dauId, String factor) {
        return r.id() + "|" + dauId + "|" + (factor == null ? "" : factor);
    }

    static String key(CompiledRule r, String target) {
        return r.id() + "|" + target;
    }

    private void raise(CompiledRule r, DeviceRef ref, String factor, String targetName, String value, String limit,
                       String detail, Instant at) {
        raise(r, ref, factor, targetName, value, limit, detail, at, null);
    }

    /**
     * 触发一次：没有没关闭的就新建一条（发 ALARM_RAISED），有就累计（恢复过的重新算未恢复，发 ALARM_UPDATED）。
     *
     * @param target 和设备无关的对象（转发链路），设备类为空
     */
    private void raise(CompiledRule r, DeviceRef ref, String factor, String targetName, String value, String limit,
                       String detail, Instant at, String target) {
        String key = target != null ? key(r, target) : key(r, ref.dauId(), factor);
        open.compute(key, (k, a) -> {
            if (a == null) {
                OpenAlarm created = new OpenAlarm(Ids.next(), k, r.id(), r.name(), r.type(), r.level(), ref, factor,
                        targetName, value, limit, detail, at, at, 1, "OPEN", null);
                keysById.put(created.getId(), k);
                store.inserted(created);
                bus.publish(new HubEvent.AlarmRaised(created.info(), clock.instant()));
                log.debug("报警产生：{} {} {}", ref.displayName(), r.type(), factor);
                return created;
            }
            boolean revived = a.touch(value, limit, detail, r.level(), at);
            if (revived) {
                store.updated(a);
                bus.publish(new HubEvent.AlarmUpdated(a.info(), clock.instant()));
            } else if (!a.getLastAt().isBefore(a.writtenAt.plus(props.getProgressInterval()))) {
                store.updated(a);
            }
            return a;
        });
    }

    /**
     * 回到正常：记恢复时间（发 ALARM_UPDATED，并回调 {@link AlarmRecoveryListener}）；
     * 规则打开了 autoClose 的直接关闭（发 ALARM_CLOSED）。
     */
    private void recover(String key, Instant at) {
        if (!open.containsKey(key)) {
            return;
        }
        AlarmInfo[] recovered = new AlarmInfo[1];
        open.computeIfPresent(key, (k, a) -> {
            if (!a.recover(at)) {
                return a;
            }
            boolean autoClose = a.getRuleId() != null && ruleBook.find(a.getRuleId())
                    .map(r -> r.params().autoClose()).orElse(false);
            store.updated(a);
            if (!autoClose) {
                recovered[0] = a.info();
                bus.publish(new HubEvent.AlarmUpdated(recovered[0], clock.instant()));
                return a;
            }
            a.close(a.getRecoveredAt());
            store.closed(a);
            keysById.remove(a.getId());
            bus.publish(new HubEvent.AlarmClosed(a.info(), clock.instant()));
            return null;
        });
        if (recovered[0] != null) {
            recoveryListeners.orderedStream().forEach(l -> {
                try {
                    l.recovered(recovered[0]);
                } catch (RuntimeException e) {
                    log.warn("报警恢复回调出错：{}", e.toString());
                }
            });
        }
    }

    /** 处置接口确认了：内存里改状态。 @return 内存里有这条时它的快照 */
    Optional<OpenAlarm> acked(long id) {
        String key = keysById.get(id);
        if (key == null) {
            return Optional.empty();
        }
        OpenAlarm[] out = new OpenAlarm[1];
        open.computeIfPresent(key, (k, a) -> {
            if (a.getId() == id) {
                a.ack();
                out[0] = a;
            }
            return a;
        });
        return Optional.ofNullable(out[0]);
    }

    /**
     * 库里这条已经关闭了，内存里却还当它没关（处置接口的请求落到了别的平台节点上）：从内存里拿掉，
     * 同一对象再触发时新建一条、照常通知。报警状态以库为准。
     */
    void closedElsewhere(long id) {
        String key = keysById.remove(id);
        if (key == null) {
            return;
        }
        open.computeIfPresent(key, (k, a) -> a.getId() == id ? null : a);
        log.info("报警 {} 已在库里关闭，从内存里移除", id);
    }

    /** 内存里没关闭的报警和库里的状态对一遍（定时检查时）：库里关了的拿掉，库里确认了的标确认。 */
    void reconcile() {
        List<Long> ids = new ArrayList<>(keysById.keySet());
        for (int i = 0; i < ids.size(); i += 500) {
            List<Long> chunk = ids.subList(i, Math.min(ids.size(), i + 500));
            Map<Long, String> statuses = new HashMap<>();
            jdbc.query("select id, status from eh_alarm where id in ("
                            + String.join(", ", java.util.Collections.nCopies(chunk.size(), "?")) + ")",
                    rs -> {
                        statuses.put(rs.getLong("id"), rs.getString("status"));
                    }, chunk.toArray());
            for (Long id : chunk) {
                String status = statuses.get(id);
                if ("CLOSED".equals(status)) {
                    closedElsewhere(id);
                } else if ("ACKED".equals(status)) {
                    acked(id);
                }
            }
        }
    }

    /** 处置接口关闭了：从内存里拿掉，同一对象再触发时新建一条。 @return 内存里有这条时它的快照 */
    Optional<OpenAlarm> closed(long id, Instant at) {
        String key = keysById.remove(id);
        if (key == null) {
            return Optional.empty();
        }
        OpenAlarm[] out = new OpenAlarm[1];
        open.computeIfPresent(key, (k, a) -> {
            if (a.getId() != id) {
                return a;
            }
            a.close(at);
            out[0] = a;
            return null;
        });
        return Optional.ofNullable(out[0]);
    }

    // ======================= 工具 =======================

    private Map<String, DataJudge.Limit> limits(long siteId) {
        return limits.get(siteId, id -> {
            Map<String, DataJudge.Limit> out = new HashMap<>();
            jdbc.query("select factor_code, upper_limit, lower_limit, limit_type, consecutive_n from eh_site_factor "
                    + "where site_id = ? and enabled = true", rs -> {
                BigDecimal upper = rs.getBigDecimal("upper_limit");
                BigDecimal lower = rs.getBigDecimal("lower_limit");
                out.put(rs.getString("factor_code"), new DataJudge.Limit(upper, lower,
                        "ZS".equals(rs.getString("limit_type")), rs.getInt("consecutive_n")));
            }, id);
            return Map.copyOf(out);
        });
    }

    /** 站点因子改过了（测试用；页面改的最迟 30 秒生效）。 */
    public void invalidateLimits() {
        limits.invalidateAll();
    }

    private String format(Instant t) {
        return t == null ? "-" : TIME.format(t.atZone(zone));
    }

    private static String periodName(String period) {
        return Messages.getOrDefault("platform.alarmRule.option.period." + period, period);
    }

    // ======================= 生命周期 =======================

    @Override
    public void start() {
        // 停止后又启动（应用上下文 stop / start）：上次停止时关掉的写库队列重新打开，不然报警只在内存里、写不进库
        store.reopen();
        ruleBook.rebuildQuietly();
        // 拿到租约时从库里加载没关闭的报警（单节点启动时当场拿到；多节点时接管上一任留下的），失去时清掉内存。
        // 回调只登记一次：再次启动时租约组件自己会重新去抢，抢到了照样回调
        if (!leaseRegistered) {
            leaseRegistered = true;
            leases.register(Leases.ALARM, this::leaseChanged);
        }
        if (props.isEnabled()) {
            subscription = bus.subscribeBatch(new EventBus.Spec("platform-alarm", EnumSet.of(EventType.DATA_RTD,
                    EventType.DATA_STAT, EventType.SESSION_ONLINE, EventType.KEY_EVENT), props.getQueueCapacity(),
                    EventBus.Overflow.DROP_NEWEST, Math.max(1, props.getPartitions()), 256), this::onBatch);
            ticker = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("eh-alarm-tick").factory());
            long tick = props.getTickInterval().toMillis();
            ticker.scheduleWithFixedDelay(quietly("报警定时检查", this::tick), tick, tick, TimeUnit.MILLISECONDS);
            long refresh = props.getRuleRefreshInterval().toMillis();
            ticker.scheduleWithFixedDelay(quietly("报警规则刷新", ruleBook::rebuildQuietly), refresh, refresh,
                    TimeUnit.MILLISECONDS);
        }
        running = true;
        log.info("报警引擎已启动：{} 条规则，{} 条没关闭的报警", ruleBook.ruleCount(), open.size());
    }

    /** 租约拿到 / 失去。拿到时还没开始判断（先跑回调再算持有），失去时已经停止判断。 */
    private void leaseChanged(boolean held) {
        open.clear();
        keysById.clear();
        series.clear();
        downSince.clear();
        if (!held) {
            return;
        }
        try {
            List<OpenAlarm> restored = jdbc.query(AlarmStore.SELECT_OPEN, (rs, i) -> restore(rs));
            for (OpenAlarm a : restored) {
                if (a != null) {
                    open.put(a.getKey(), a);
                    keysById.put(a.getId(), a.getKey());
                }
            }
            if (!open.isEmpty()) {
                log.info("恢复 {} 条没关闭的报警", open.size());
            }
        } catch (RuntimeException e) {
            log.warn("恢复没关闭的报警失败：{}", e.toString());
        }
    }

    private OpenAlarm restore(ResultSet rs) throws SQLException {
        RuleType type = RuleType.of(rs.getString("alarm_type"));
        if (type == null) {
            return null;
        }
        String mn = rs.getString("mn");
        String target = rs.getString("target_name");
        DeviceRef ref = new DeviceRef(mn == null ? "" : mn, rs.getObject("dau_id", Long.class),
                rs.getObject("site_id", Long.class), target, rs.getObject("org_id", Long.class));
        if (target == null && ref.siteId() != null) {
            ref = new DeviceRef(ref.mn(), ref.dauId(), ref.siteId(), siteName(ref.siteId()), ref.orgId());
        }
        return new OpenAlarm(rs.getLong("id"), rs.getString("alarm_key"), rs.getObject("rule_id", Long.class),
                rs.getString("rule_name"), type, rs.getInt("alarm_level"), ref, rs.getString("factor_code"), target,
                rs.getString("alarm_value"), rs.getString("limit_value"), rs.getString("detail"),
                DbTimes.get(rs, "first_at"), DbTimes.get(rs, "last_at"), rs.getInt("hits"), rs.getString("status"),
                DbTimes.get(rs, "recovered_at"));
    }

    private String siteName(long siteId) {
        return jdbc.query("select name from eh_site where id = ?", (rs, i) -> rs.getString(1), siteId).stream()
                .findFirst().orElse(null);
    }

    private static Runnable quietly(String what, Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.warn("{}失败：{}", what, e.toString());
            }
        };
    }

    @Override
    public void stop() {
        running = false;
        EventBus.Subscription s = subscription;
        subscription = null;
        if (s != null) {
            s.close(Duration.ofSeconds(5));
        }
        if (ticker != null) {
            ticker.shutdownNow();
        }
        // 节流没写的进度补写一次
        for (OpenAlarm a : open.values()) {
            if (a.getLastAt().isAfter(a.writtenAt)) {
                store.updated(a);
            }
        }
        store.close();
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
