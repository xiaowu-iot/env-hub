package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.integration.push.PushDtos.ReplayRequest;
import io.github.xiaowuiot.env.integration.push.PushDtos.ReplayResult;
import io.github.xiaowuiot.env.integration.support.ScopeGuard;
import io.github.xiaowuiot.env.integration.support.SiteScope;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.StatRow;
import io.github.xiaowuiot.env.platform.data.store.StatStore;
import io.github.xiaowuiot.env.platform.org.OrgHierarchy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * 按时段补推：接收方停机、目标配置错了一段时间，事后把那段时间的监测数据（实时、分钟 / 小时 / 日）从库里读出来，
 * 重建成事件，按订阅的范围、周期、因子、过滤条件和模板再推一遍。报文 data 里带 {@code replay: true}，消息 ID 是新的。
 * <p>
 * 只补监测数据：上下线、命令、报警这类事件没有完整落库，补不出来。单次有条数上限（默认 5 万条），超过时截断并告知，
 * 缩小时间段再补。投递走正常的通道：内存队列满了落 outbox，不会把内存撑爆。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.INTEGRATION)
public class PushReplayService {

    private static final TypeReference<Map<String, Map<String, String>>> VALUES = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, String>> EXT = new TypeReference<>() {
    };
    private static final Map<DataTables.Kind, String> STAT_CN = Map.of(DataTables.Kind.MINUTE, "2051",
            DataTables.Kind.HOUR, "2061", DataTables.Kind.DAY, "2031");
    private static final Map<DataTables.Kind, HubEvent.Period> STAT_PERIOD = Map.of(DataTables.Kind.MINUTE,
            HubEvent.Period.MINUTE, DataTables.Kind.HOUR, HubEvent.Period.HOUR, DataTables.Kind.DAY,
            HubEvent.Period.DAY);

    /** 补推读库一页多少行 */
    private int page = 2_000;
    /** 订阅范围内的数采仪不超过这么多台时，在 SQL 里按数采仪筛 */
    private int inLimit = 500;

    private final PushSubscriptionRepository subscriptions;
    private final ObjectProvider<PushDispatcher> dispatcher;
    private final ObjectProvider<DataTables> tables;
    private final ObjectProvider<OrgHierarchy> hierarchy;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final IntegrationProperties props;
    private final Clock clock;
    private final ScopeGuard scopes;

    public PushReplayService(PushSubscriptionRepository subscriptions, ObjectProvider<PushDispatcher> dispatcher,
                             ObjectProvider<DataTables> tables, ObjectProvider<OrgHierarchy> hierarchy,
                             JdbcTemplate jdbc, JsonMapper json, IntegrationProperties props, Clock clock,
                             ScopeGuard scopes) {
        this.subscriptions = subscriptions;
        this.dispatcher = dispatcher;
        this.tables = tables;
        this.hierarchy = hierarchy;
        this.jdbc = jdbc;
        this.json = json;
        this.props = props;
        this.clock = clock;
        this.scopes = scopes;
    }

    /** 调整分页大小和「在 SQL 里筛数采仪」的台数上限，测试分页边界用。 */
    void paging(int page, int inLimit) {
        this.page = Math.max(1, page);
        this.inLimit = Math.max(0, inLimit);
    }

    /** 补推是往全局目标推数据，只允许不受限用户。 */
    public ReplayResult replay(ReplayRequest request) {
        scopes.requireUnrestricted();
        if (!request.end().isAfter(request.begin())) {
            throw BizException.badRequest(Messages.get("push.range.endAfterStart"));
        }
        int maxDays = Math.max(1, props.getPush().getReplayMaxDays());
        if (Duration.between(request.begin(), request.end()).compareTo(Duration.ofDays(maxDays)) > 0) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "push.replay.maxDays", maxDays);
        }
        PushSubscription s = subscriptions.findById(request.subscriptionId())
                .orElseThrow(() -> BizException.notFound(Messages.get("push.subscription")));
        PushDispatcher d = dispatcher.getIfAvailable();
        DataTables t = tables.getIfAvailable();
        if (d == null || t == null) {
            // 推送中心关了，或者本节点没有平台模块（读不到监测数据）
            throw new BizException(CommonError.UNAVAILABLE);
        }
        if (!d.active(s.getId())) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.replay.inactive");
        }
        Set<EventType> wanted = types(request.dataTypes(), PushTargetCodec.parseTypes(s.getEventTypes()));
        if (wanted.isEmpty()) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.replay.noDataType");
        }
        Map<Long, DeviceRef> devices = devices(PushTargetCodec.scope(s));
        int limit = Math.max(1, props.getPush().getReplayMaxMessages());
        Counter counter = new Counter(limit);
        if (!devices.isEmpty()) {
            if (wanted.contains(EventType.DATA_RTD)) {
                replayRtd(t, s.getId(), devices, request, d, counter);
            }
            if (wanted.contains(EventType.DATA_STAT)) {
                Set<HubEvent.Period> periods = PushTargetCodec.parsePeriods(s.getPeriods());
                for (DataTables.Kind kind : List.of(DataTables.Kind.MINUTE, DataTables.Kind.HOUR, DataTables.Kind.DAY)) {
                    if (periods.isEmpty() || periods.contains(STAT_PERIOD.get(kind))) {
                        replayStat(t, kind, s.getId(), devices, request, d, counter);
                    }
                }
            }
        }
        log.info("推送订阅 {} 按时段补推 {} ~ {}：{} 条{}", s.getName(), request.begin(), request.end(), counter.queued,
                counter.truncated ? "（超过上限，已截断）" : "");
        return new ReplayResult(counter.queued, counter.truncated);
    }

    /** 要补的数据类型：请求里给的（只认 data.rtd / data.stat）和订阅里有的取交集。 */
    private static Set<EventType> types(Set<String> requested, Set<EventType> subscribed) {
        Set<EventType> out = EnumSet.noneOf(EventType.class);
        Set<EventType> replayable = EnumSet.of(EventType.DATA_RTD, EventType.DATA_STAT);
        if (requested == null || requested.isEmpty()) {
            out.addAll(replayable);
        } else {
            for (String code : requested) {
                try {
                    out.add(EventType.ofCode(code.trim()));
                } catch (IllegalArgumentException e) {
                    throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.unknownEventType", code);
                }
            }
            out.retainAll(replayable);
        }
        out.retainAll(subscribed);
        return out;
    }

    /** 订阅范围内登记了的数采仪。 */
    private Map<Long, DeviceRef> devices(SiteScope scope) {
        OrgHierarchy h = hierarchy.getIfAvailable();
        BiPredicate<Long, Long> orgContains = h == null ? Objects::equals : h::contains;
        Map<Long, DeviceRef> out = new HashMap<>();
        jdbc.query("select d.id, d.mn, d.site_id, s.name site_name, s.org_id from eh_dau d "
                + "left join eh_site s on s.id = d.site_id where d.mn is not null", rs -> {
            DeviceRef ref = new DeviceRef(rs.getString("mn"), rs.getLong("id"), rs.getObject("site_id", Long.class),
                    rs.getString("site_name"), rs.getObject("org_id", Long.class));
            if (scope.matches(ref, orgContains)) {
                out.put(ref.dauId(), ref);
            }
        });
        return out;
    }

    private void replayRtd(DataTables t, long subscriptionId, Map<Long, DeviceRef> devices, ReplayRequest r,
                           PushDispatcher d, Counter counter) {
        String inDevices = deviceFilter(devices, inLimit);
        for (String table : t.tablesBetween(DataTables.Kind.RTD, r.begin(), r.end())) {
            // 按（时间, 数采仪）分页往后翻：先按订阅范围筛、再计数，不会因为前面一页里别的设备多就少推
            LocalDateTime lastTime = null;
            long lastDau = 0;
            while (true) {
                if (counter.full()) {
                    return;
                }
                List<Object[]> rows = new ArrayList<>();
                long[] read = {0};
                Object[] cursor = {lastTime, lastDau};
                String sql = "select dau_id, data_time, refill, data_json from " + table + " where data_time < ? and "
                        + (lastTime == null ? "data_time >= ?" : "(data_time > ? or (data_time = ? and dau_id > ?))")
                        + inDevices + " order by data_time, dau_id limit " + page;
                Object[] args = lastTime == null ? new Object[]{ts(r.end()), ts(r.begin())}
                        : new Object[]{ts(r.end()), lastTime, lastTime, lastDau};
                jdbc.query(sql, rs -> {
                    read[0]++;
                    long dauId = rs.getLong("dau_id");
                    LocalDateTime time = rs.getObject("data_time", LocalDateTime.class);
                    cursor[0] = time;
                    cursor[1] = dauId;
                    if (devices.containsKey(dauId)) {
                        rows.add(new Object[]{dauId, time, rs.getBoolean("refill"), rs.getString("data_json")});
                    }
                }, args);
                Instant now = clock.instant();
                for (Object[] row : rows) {
                    if (counter.full()) {
                        return;
                    }
                    HubEvent e = new HubEvent.RtdReported(devices.get((Long) row[0]), null,
                            ((LocalDateTime) row[1]).toInstant(ZoneOffset.UTC), (Boolean) row[2],
                            values((String) row[3]), now);
                    counter.add(d.replay(subscriptionId, e));
                }
                if (read[0] < page) {
                    break;
                }
                lastTime = (LocalDateTime) cursor[0];
                lastDau = (Long) cursor[1];
            }
        }
    }

    private void replayStat(DataTables t, DataTables.Kind kind, long subscriptionId, Map<Long, DeviceRef> devices,
                            ReplayRequest r, PushDispatcher d, Counter counter) {
        String inDevices = deviceFilter(devices, inLimit);
        for (String table : t.tablesBetween(kind, r.begin(), r.end())) {
            // 一个时段一台数采仪的各因子合成一条（和上报的一包对应）。按（时间, 数采仪, 因子）分页往后翻，
            // 同一组的行是连在一起的：组跨页时留到下一页接着拼，组齐了才推
            List<StatRow> group = new ArrayList<>();
            LocalDateTime lastTime = null;
            long lastDau = 0;
            String lastFactor = null;
            while (true) {
                if (counter.full()) {
                    return;
                }
                List<StatRow> rows = new ArrayList<>();
                long[] read = {0};
                Object[] cursor = {lastTime, lastDau, lastFactor};
                String sql = "select * from " + table + " where data_time < ? and "
                        + (lastTime == null ? "data_time >= ?"
                        : "(data_time > ? or (data_time = ? and dau_id > ?) "
                        + "or (data_time = ? and dau_id = ? and factor_code > ?))")
                        + inDevices + " order by data_time, dau_id, factor_code limit " + page;
                Object[] args = lastTime == null ? new Object[]{ts(r.end()), ts(r.begin())}
                        : new Object[]{ts(r.end()), lastTime, lastTime, lastDau, lastTime, lastDau, lastFactor};
                jdbc.query(sql, rs -> {
                    read[0]++;
                    long dauId = rs.getLong("dau_id");
                    cursor[0] = rs.getObject("data_time", LocalDateTime.class);
                    cursor[1] = dauId;
                    cursor[2] = rs.getString("factor_code");
                    if (devices.containsKey(dauId)) {
                        rows.add(StatStore.read(rs, kind));
                    }
                }, args);
                for (StatRow row : rows) {
                    if (!group.isEmpty() && !sameGroup(group.getFirst(), row)) {
                        if (counter.full()) {
                            return;
                        }
                        pushStat(kind, subscriptionId, devices, group, d, counter);
                        group = new ArrayList<>();
                    }
                    group.add(row);
                }
                if (read[0] < page) {
                    break;
                }
                lastTime = (LocalDateTime) cursor[0];
                lastDau = (Long) cursor[1];
                lastFactor = (String) cursor[2];
            }
            if (!group.isEmpty()) {
                if (counter.full()) {
                    return;
                }
                pushStat(kind, subscriptionId, devices, group, d, counter);
            }
        }
    }

    private static boolean sameGroup(StatRow a, StatRow b) {
        return a.dauId() == b.dauId() && Objects.equals(a.dataTime(), b.dataTime());
    }

    private void pushStat(DataTables.Kind kind, long subscriptionId, Map<Long, DeviceRef> devices, List<StatRow> rows,
                          PushDispatcher d, Counter counter) {
        StatRow first = rows.getFirst();
        Map<String, Map<String, String>> values = new LinkedHashMap<>();
        boolean refill = false;
        boolean fetched = false;
        Long commandId = null;
        for (StatRow row : rows) {
            values.put(row.factorCode(), fields(row));
            refill |= row.refill();
            fetched |= "FETCH".equals(row.source());
            commandId = commandId != null ? commandId : row.commandId();
        }
        HubEvent e = new HubEvent.StatReported(devices.get(first.dauId()), null, STAT_CN.get(kind),
                STAT_PERIOD.get(kind), first.dataTime(), refill, fetched, commandId, values, clock.instant());
        counter.add(d.replay(subscriptionId, e));
    }

    /**
     * 订阅范围内的数采仪不多时直接在 SQL 里筛（ID 是库里读出来的数字，可以直接拼）；多的时候按页读出来在内存里筛。
     */
    private static String deviceFilter(Map<Long, DeviceRef> devices, int inLimit) {
        if (devices.size() > inLimit) {
            return "";
        }
        StringBuilder sb = new StringBuilder(" and dau_id in (");
        boolean first = true;
        for (Long id : devices.keySet()) {
            sb.append(first ? "" : ",").append(id.longValue());
            first = false;
        }
        return sb.append(')').toString();
    }

    /** 统计值还原成报文里的写法：Min / Avg / Max / Cou / ZsMin / ZsAvg / ZsMax、Flag、EFlag 和其余字段。 */
    private Map<String, String> fields(StatRow row) {
        Map<String, String> f = new LinkedHashMap<>();
        BigDecimal[] v = row.values();
        for (int i = 0; i < v.length; i++) {
            if (v[i] != null) {
                BigDecimal s = v[i].stripTrailingZeros();
                f.put(StatRow.FIELDS.get(i), (s.scale() < 0 ? s.setScale(0) : s).toPlainString());
            }
        }
        if (row.ext() != null && !row.ext().isBlank()) {
            try {
                json.readValue(row.ext(), EXT).forEach(f::putIfAbsent);
            } catch (JacksonException e) {
                log.debug("统计数据扩展字段解析失败：{}", e.getOriginalMessage());
            }
        }
        if (row.flag() != null) {
            f.put("Flag", row.flag());
        }
        if (row.eflag() != null) {
            f.put("EFlag", row.eflag());
        }
        return f;
    }

    private Map<String, Map<String, String>> values(String data) {
        if (data == null || data.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(data, VALUES);
        } catch (JacksonException e) {
            return Map.of();
        }
    }

    private static LocalDateTime ts(Instant t) {
        return LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }

    /** 补推条数和上限。 */
    private static final class Counter {
        final int limit;
        int queued;
        boolean truncated;

        Counter(int limit) {
            this.limit = limit;
        }

        boolean full() {
            if (queued >= limit) {
                truncated = true;
                return true;
            }
            return false;
        }

        int remaining() {
            return Math.max(0, limit - queued);
        }

        void add(int n) {
            queued += n;
        }
    }
}
