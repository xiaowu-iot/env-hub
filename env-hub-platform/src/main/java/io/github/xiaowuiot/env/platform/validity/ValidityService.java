package io.github.xiaowuiot.env.platform.validity;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.data.DataHook;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.data.FactorCatalog;
import io.github.xiaowuiot.env.platform.data.SiteFactors;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.RecordStore;
import io.github.xiaowuiot.env.platform.data.store.StatRow;
import io.github.xiaowuiot.env.platform.lease.Leases;
import io.github.xiaowuiot.env.platform.ledger.DauStatusLog;
import io.github.xiaowuiot.env.platform.ledger.Site;
import io.github.xiaowuiot.env.platform.ledger.SiteRepository;
import io.github.xiaowuiot.env.platform.validity.FlagRules.Status;
import io.github.xiaowuiot.env.platform.validity.rule.DauActivity;
import io.github.xiaowuiot.env.platform.validity.rule.DayJudge;
import io.github.xiaowuiot.env.platform.validity.rule.HourJudge;
import io.github.xiaowuiot.env.platform.validity.rule.ProcessJudge;
import io.github.xiaowuiot.env.platform.validity.rule.SourceKind;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 数据完整性 / 有效性（详细设计 4.5，HJ 212—2025 附录 G、8.1.1、8.2.1）。
 * <p>
 * 站点因子配置里启用的因子，每台数采仪每小时一个状态。判定算法在 {@link HourJudge}（不依赖 Spring，单独测）：
 * 2025 版设备在废水、废气站点上按附录 G 完整判定（标记、数值、修正、数据组、有效分钟数、工况参数）；
 * 2017 / 2005 版设备和其他类型站点按 {@link FlagRules} 的简化规则判定。
 * 一小时过去 {@code grace-minutes} 还没有小时数据、数采仪整个小时都在用的算缺数（MISSING）；
 * 数采仪登记（激活）之前、停用期间（按 {@code eh_dau_status_log} 还原的区间）的小时不记缺数。
 * <p>
 * 什么时候算：小时数据入库后增量重算那一小时（补传、补采的分钟数据也触发）；后台每 10 分钟补算最近 48 小时；
 * 补采完成后重算对应时段；页面可以手动重算。重算完通知 {@link ValidityListener}（排放量计算）。
 * 站点有几台数采仪时，因子归哪台：监测设备台账里挂在哪台就是哪台；只有一台就是它；都没登记时看这段时间谁报了这个因子，
 * 谁都没报就每台都算。
 */
@Slf4j
public class ValidityService implements DataHook {

    public static final String PENDING = "PENDING";

    /** 2025 版标记里数据算有效的（表 10 的 N 和表 11 的生产工况标记），数分钟数据用 */
    private static final List<String> VALID_FLAGS_2025 = List.of("N", "St", "Stc", "Sth", "Sd", "B", "Sr");
    private static final String FIVE_MINUTE_CN = "2111";
    /** 状态 → {@link Status#severity()}，SQL 里取最差的用。 */
    private static final String SEVERITY_SQL = "case status when 'MISSING' then 5 when 'INVALID' then 4 "
            + "when 'STOPPED' then 3 when 'CORRECTED' then 2 else 1 end";

    private final JdbcTemplate jdbc;
    private final DataTables tables;
    private final DauCatalog daus;
    private final SiteFactors siteFactors;
    private final DataScopes scopes;
    private final SiteRepository sites;
    private final ValidityProperties props;
    private final Clock clock;
    private final ZoneId zone;
    private final TransactionTemplate tx;
    private final FactorCatalog factors;
    private final RecordStore records;
    private final Supplier<List<ValidityListener>> listeners;
    private final Leases leases;
    private final HourJudge judge;
    private final HourJudge enrichedJudge;
    /** 等着增量重算的：站点 → [最早小时, 最晚小时] */
    private final Map<Long, Instant[]> pending = new ConcurrentHashMap<>();
    private final Map<Long, Object> locks = new ConcurrentHashMap<>();

    public ValidityService(JdbcTemplate jdbc, DataTables tables, DauCatalog daus, SiteFactors siteFactors,
                           DataScopes scopes, SiteRepository sites, ValidityProperties props, Clock clock, ZoneId zone,
                           TransactionTemplate tx, FactorCatalog factors, RecordStore records,
                           Supplier<List<ValidityListener>> listeners, Leases leases) {
        this.leases = leases;
        this.jdbc = jdbc;
        this.tables = tables;
        this.daus = daus;
        this.siteFactors = siteFactors;
        this.scopes = scopes;
        this.sites = sites;
        this.props = props;
        this.clock = clock;
        this.zone = zone;
        this.tx = tx;
        this.factors = factors;
        this.records = records;
        this.listeners = listeners;
        this.judge = new HourJudge(props.corrections(), props.getGasMinValidMinutes(), false);
        this.enrichedJudge = new HourJudge(props.corrections(), props.getGasMinValidMinutes(), true);
    }

    // ======================= 计算 =======================

    private record Cell(long dauId, String code, Instant hour, String status, String reason, BigDecimal original,
                        BigDecimal corrected, String flag) {
        String key() {
            return dauId + "|" + code + "|" + hour.toEpochMilli();
        }

        boolean sameAs(Cell o) {
            return status.equals(o.status) && Objects.equals(reason, o.reason) && same(original, o.original)
                    && same(corrected, o.corrected) && Objects.equals(flag, o.flag);
        }

        private static boolean same(BigDecimal a, BigDecimal b) {
            return a == null ? b == null : b != null && a.compareTo(b) == 0;
        }
    }

    /**
     * 重算一个站点 [from, to] 内各小时的状态（只改有变化的行），返回改了几行。
     */
    public int recompute(long siteId, Instant from, Instant to) {
        Object lock = locks.computeIfAbsent(siteId, k -> new Object());
        synchronized (lock) {
            Integer n = tx.execute(s -> doRecompute(siteId, from, to));
            return n == null ? 0 : n;
        }
    }

    private int doRecompute(long siteId, Instant from, Instant to) {
        Instant now = clock.instant();
        Instant start = from.truncatedTo(ChronoUnit.HOURS);
        Instant last = (to.isAfter(now) ? now : to).truncatedTo(ChronoUnit.HOURS);
        if (last.isBefore(start)) {
            return 0;
        }
        List<String> types = jdbc.queryForList("select site_type from eh_site where id = ?", String.class, siteId);
        SourceKind kind = SourceKind.ofSiteType(types.isEmpty() ? null : types.getFirst());
        List<DauCatalog.DauInfo> ds = daus.bySites(List.of(siteId));
        Set<String> codes = siteFactors.of(siteId).values().stream().filter(SiteFactors.Config::enabled)
                .map(SiteFactors.Config::factorCode).collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> main = mainPollutants(siteId, kind, codes);
        Map<String, Cell> computed = new LinkedHashMap<>();
        List<ValidityListener.JudgedHour> judged = new ArrayList<>();
        if (!ds.isEmpty() && !codes.isEmpty()) {
            Map<Long, DauCatalog.DauInfo> byId = new LinkedHashMap<>();
            ds.forEach(d -> byId.put(d.id(), d));
            // 要读的因子：启用的，加上判数据组要用的流量、流量参数、氧含量
            Set<String> read = new LinkedHashSet<>(codes);
            if (kind.flowCode() != null) {
                read.add(kind.flowCode());
            }
            if (kind == SourceKind.GAS) {
                read.addAll(SourceKind.GAS_FLOW_PARAMS);
                read.add(SourceKind.OXYGEN);
            }
            // 小时数据：数采仪 → 小时 → 因子 → 值
            Map<Long, Map<Long, Map<String, HourJudge.Value>>> values = new HashMap<>();
            Map<String, Set<Long>> reported = new HashMap<>();
            for (String table : tables.tablesBetween(DataTables.Kind.HOUR, start, last)) {
                SqlConditions c = new SqlConditions().in("dau_id", byId.keySet()).in("factor_code", read)
                        .raw("data_time >= ?", DbTimes.toDb(start)).raw("data_time <= ?", DbTimes.toDb(last));
                jdbc.query("select dau_id, factor_code, data_time, v_min, v_avg, v_max, v_cou, zs_avg, flag from "
                        + table + c.where(), rs -> {
                    long dauId = rs.getLong("dau_id");
                    String code = rs.getString("factor_code");
                    values.computeIfAbsent(dauId, k -> new HashMap<>())
                            .computeIfAbsent(DbTimes.get(rs, "data_time").toEpochMilli(), k -> new HashMap<>())
                            .put(code, new HourJudge.Value(rs.getBigDecimal("v_min"), rs.getBigDecimal("v_avg"),
                                    rs.getBigDecimal("v_max"), rs.getBigDecimal("v_cou"), rs.getBigDecimal("zs_avg"),
                                    rs.getString("flag")));
                    if (codes.contains(code)) {
                        reported.computeIfAbsent(code, k -> new HashSet<>()).add(dauId);
                    }
                }, c.args());
            }
            if (byId.size() > 1) {
                // 几台数采仪分不清因子归属时看最近 7 天谁报过，结果不随这次重算的时间段长短变来变去
                reported.clear();
                for (String table : tables.tablesBetween(DataTables.Kind.HOUR, start.minus(Duration.ofDays(7)),
                        last)) {
                    SqlConditions c = new SqlConditions().in("dau_id", byId.keySet()).in("factor_code", codes)
                            .raw("data_time >= ?", DbTimes.toDb(start.minus(Duration.ofDays(7))))
                            .raw("data_time <= ?", DbTimes.toDb(last));
                    jdbc.query("select distinct dau_id, factor_code from " + table + c.where(), rs -> {
                        reported.computeIfAbsent(rs.getString("factor_code"), k -> new HashSet<>())
                                .add(rs.getLong("dau_id"));
                    }, c.args());
                }
            }
            Map<String, Set<Long>> owners = owners(byId.keySet(), codes, reported);
            Map<Long, Set<String>> owned = new LinkedHashMap<>();
            owners.forEach((code, ids) -> ids.forEach(id -> owned.computeIfAbsent(id, k -> new LinkedHashSet<>())
                    .add(code)));
            Map<Long, Map<String, BigDecimal>> ranges = rangeUppers(byId.keySet());
            Map<Long, Instant> registered = registeredAt(byId.values());
            Map<Long, DauActivity> activity = activity(byId.values());
            Map<Long, Map<Long, Map<String, Integer>>> minutes = validMinutes(kind, byId.values(), owned, main,
                    start, last);
            Map<Long, Map<Long, Map<String, List<ProcessJudge.Sample>>>> fiveMinute = fiveMinute(kind,
                    byId.values(), owned, start, last);
            Duration grace = Duration.ofHours(1).plusMinutes(props.getGraceMinutes());
            HourJudge j = props.getOxygenEnrichedSites().contains(siteId) ? enrichedJudge : judge;
            for (Map.Entry<Long, Set<String>> e : owned.entrySet()) {
                DauCatalog.DauInfo d = byId.get(e.getKey());
                long dauId = d.id();
                Instant reg = registered.get(dauId);
                boolean annexG = HourJudge.annexG(d.version(), kind);
                boolean gasMinutes = annexG && kind == SourceKind.GAS && props.getGasMinValidMinutes() > 0;
                for (Instant h = start; !h.isAfter(last); h = h.plus(Duration.ofHours(1))) {
                    if (reg != null && h.isBefore(reg)) {
                        continue;
                    }
                    long key = h.toEpochMilli();
                    Map<String, HourJudge.Value> vs = values.getOrDefault(dauId, Map.of()).getOrDefault(key, Map.of());
                    Map<String, Integer> mins = gasMinutes
                            ? minutes.getOrDefault(dauId, Map.of()).getOrDefault(key, Map.of()) : null;
                    Map<String, List<ProcessJudge.Sample>> five = annexG
                            ? fiveMinute.getOrDefault(dauId, Map.of()).getOrDefault(key, Map.of()) : Map.of();
                    boolean pastGrace = !now.isBefore(h.plus(grace));
                    boolean active = activity.get(dauId).activeThroughout(h);
                    if (vs.isEmpty() && five.isEmpty() && !(pastGrace && active)) {
                        // 没数据，又不用记缺数
                        continue;
                    }
                    Map<String, HourJudge.Result> results = j.judge(new HourJudge.Input(d.version(), kind, vs,
                            e.getValue(), main, ranges.getOrDefault(dauId, Map.of()), mins, five));
                    Map<String, HourJudge.Result> kept = new LinkedHashMap<>();
                    for (HourJudge.Result r : results.values()) {
                        if (r.status() == Status.MISSING && !(pastGrace && active)) {
                            continue;
                        }
                        // 还在宽限期里、同一小时的流量还没到：先不判，等流量到了或过了宽限期再算
                        if (!pastGrace && r.reasons().contains("GROUP_FLOW_MISSING")) {
                            continue;
                        }
                        kept.put(r.code(), r);
                        Cell cell = new Cell(dauId, r.code(), h, r.status().name(), cut(r.reason()),
                                r.originalValue(), r.correctedValue(), r.flag());
                        computed.put(cell.key(), cell);
                    }
                    if (!kept.isEmpty()) {
                        judged.add(new ValidityListener.JudgedHour(dauId, d.version(), h, vs, kept));
                    }
                }
            }
        }
        int n = apply(siteId, start, last, computed, now);
        ValidityListener.SiteHours hours = new ValidityListener.SiteHours(siteId, kind, start, last, main, judged);
        for (ValidityListener l : listeners.get()) {
            l.recomputed(hours);
        }
        return n;
    }

    private static String cut(String reason) {
        return reason == null || reason.length() <= 255 ? reason : reason.substring(0, 255);
    }

    /** 主要污染物：表 G.1 / G.2 列的，加上站点因子配置里勾了「参与排放量」的；只留启用的，不含流量。 */
    private Set<String> mainPollutants(long siteId, SourceKind kind, Set<String> codes) {
        Set<String> main = new LinkedHashSet<>(kind.mainPollutants());
        if (kind != SourceKind.OTHER) {
            main.addAll(jdbc.queryForList("select factor_code from eh_site_factor where site_id = ? and enabled = true "
                    + "and emission = true", String.class, siteId));
            main.remove(kind.flowCode());
        }
        main.retainAll(codes);
        return main;
    }

    /** 监测设备台账里的工作量程上限：数采仪 → 因子 → 上限。 */
    private Map<Long, Map<String, BigDecimal>> rangeUppers(Collection<Long> dauIds) {
        Map<Long, Map<String, BigDecimal>> out = new HashMap<>();
        SqlConditions c = new SqlConditions().in("dau_id", dauIds).raw("factor_code is not null")
                .raw("range_upper is not null");
        jdbc.query("select dau_id, factor_code, range_upper from eh_instrument" + c.where(), rs -> {
            out.computeIfAbsent(rs.getLong("dau_id"), k -> new HashMap<>()).put(rs.getString("factor_code"),
                    rs.getBigDecimal("range_upper"));
        }, c.args());
        return out;
    }

    /** 登记时间：建档时间和 2025 版激活时间取晚的，所在整点起算。 */
    private Map<Long, Instant> registeredAt(Collection<DauCatalog.DauInfo> ds) {
        Map<Long, Instant> out = new HashMap<>();
        for (DauCatalog.DauInfo d : ds) {
            if (d.createdAt() != null) {
                out.put(d.id(), d.createdAt().truncatedTo(ChronoUnit.HOURS));
            }
        }
        SqlConditions c = new SqlConditions().in("id", ds.stream().map(DauCatalog.DauInfo::id).toList())
                .raw("activated_at is not null");
        jdbc.query("select id, activated_at from eh_dau" + c.where(), rs -> {
            Instant a = DbTimes.get(rs, "activated_at").truncatedTo(ChronoUnit.HOURS);
            out.merge(rs.getLong("id"), a, (x, y) -> x.isAfter(y) ? x : y);
        }, c.args());
        return out;
    }

    /** 启用 / 停用记录还原出的在用区间。 */
    private Map<Long, DauActivity> activity(Collection<DauCatalog.DauInfo> ds) {
        Map<Long, List<DauActivity.Change>> changes = new HashMap<>();
        SqlConditions c = new SqlConditions().in("dau_id", ds.stream().map(DauCatalog.DauInfo::id).toList())
                .in("action", List.of(DauStatusLog.ENABLE, DauStatusLog.DISABLE));
        jdbc.query("select dau_id, action, changed_at from eh_dau_status_log" + c.where(), rs -> {
            changes.computeIfAbsent(rs.getLong("dau_id"), k -> new ArrayList<>()).add(new DauActivity.Change(
                    DbTimes.get(rs, "changed_at"), DauStatusLog.ENABLE.equals(rs.getString("action"))));
        }, c.args());
        Map<Long, DauActivity> out = new HashMap<>();
        for (DauCatalog.DauInfo d : ds) {
            out.put(d.id(), new DauActivity(d.active(), changes.getOrDefault(d.id(), List.of())));
        }
        return out;
    }

    /**
     * 2025 版废气数采仪各小时的有效分钟数据个数（G.3 b）），只数主要污染物和流量。统计时段左闭右开（8.1.1 f））：
     * 分钟数据的 DataTime 落在 [h, h+1) 的算这一小时。分钟数据只按标记判定有效（表 10），不再做数值判定和修正。
     */
    private Map<Long, Map<Long, Map<String, Integer>>> validMinutes(SourceKind kind,
                                                                    Collection<DauCatalog.DauInfo> ds,
                                                                    Map<Long, Set<String>> owned, Set<String> main,
                                                                    Instant start, Instant last) {
        Map<Long, Map<Long, Map<String, Integer>>> out = new HashMap<>();
        if (kind != SourceKind.GAS || props.getGasMinValidMinutes() <= 0) {
            return out;
        }
        List<Long> ids = ds.stream().filter(d -> HourJudge.annexG(d.version(), kind)).map(DauCatalog.DauInfo::id)
                .filter(owned::containsKey).toList();
        if (ids.isEmpty()) {
            return out;
        }
        Set<String> codes = new HashSet<>(main);
        codes.add(SourceKind.GAS_FLOW);
        Instant end = last.plus(Duration.ofHours(1));
        String flags = VALID_FLAGS_2025.stream().map(f -> "?").collect(Collectors.joining(", "));
        for (String table : tables.tablesBetween(DataTables.Kind.MINUTE, start, end)) {
            SqlConditions c = new SqlConditions().in("dau_id", ids).in("factor_code", codes)
                    .raw("data_time >= ?", DbTimes.toDb(start)).raw("data_time < ?", DbTimes.toDb(end))
                    .raw("(flag is null or flag in (" + flags + "))", VALID_FLAGS_2025.toArray())
                    .raw("(v_avg is not null or v_cou is not null)");
            jdbc.query("select dau_id, factor_code, data_time from " + table + c.where(), rs -> {
                long hour = DbTimes.get(rs, "data_time").truncatedTo(ChronoUnit.HOURS).toEpochMilli();
                out.computeIfAbsent(rs.getLong("dau_id"), k -> new HashMap<>())
                        .computeIfAbsent(hour, k -> new HashMap<>()).merge(rs.getString("factor_code"), 1,
                                Integer::sum);
            }, c.args());
        }
        return out;
    }

    /** 2025 版废气数采仪的 2111 炉膛温度 5 min 均值（G.4 a）），站点启用了 a01901 才读。 */
    private Map<Long, Map<Long, Map<String, List<ProcessJudge.Sample>>>> fiveMinute(SourceKind kind,
            Collection<DauCatalog.DauInfo> ds, Map<Long, Set<String>> owned, Instant start, Instant last) {
        Map<Long, Map<Long, Map<String, List<ProcessJudge.Sample>>>> out = new HashMap<>();
        if (kind != SourceKind.GAS) {
            return out;
        }
        List<Long> ids = ds.stream().filter(d -> HourJudge.annexG(d.version(), kind))
                .map(DauCatalog.DauInfo::id)
                .filter(id -> owned.getOrDefault(id, Set.of()).contains(SourceKind.FURNACE_TEMP)).toList();
        if (ids.isEmpty()) {
            return out;
        }
        SqlConditions c = new SqlConditions().in("dau_id", ids).eq("cn", FIVE_MINUTE_CN)
                .raw("data_time >= ?", DbTimes.toDb(start))
                .raw("data_time < ?", DbTimes.toDb(last.plus(Duration.ofHours(1))));
        jdbc.query("select dau_id, data_time, data_json from eh_other_data" + c.where() + " order by data_time", rs -> {
            Map<String, String> f = records.parse(rs.getString("data_json")).get(SourceKind.FURNACE_TEMP);
            if (f == null) {
                return;
            }
            long hour = DbTimes.get(rs, "data_time").truncatedTo(ChronoUnit.HOURS).toEpochMilli();
            out.computeIfAbsent(rs.getLong("dau_id"), k -> new HashMap<>())
                    .computeIfAbsent(hour, k -> new HashMap<>())
                    .computeIfAbsent(SourceKind.FURNACE_TEMP, k -> new ArrayList<>())
                    .add(new ProcessJudge.Sample(StatRow.number(f.get("Avg")), f.get("Flag")));
        }, c.args());
        return out;
    }

    /** 因子归哪几台数采仪。 */
    private Map<String, Set<Long>> owners(Set<Long> dauIds, Set<String> codes, Map<String, Set<Long>> reported) {
        Map<String, Set<Long>> byInstrument = new HashMap<>();
        SqlConditions c = new SqlConditions().in("dau_id", dauIds).in("factor_code", codes);
        jdbc.query("select dau_id, factor_code from eh_instrument" + c.where(), rs -> {
            byInstrument.computeIfAbsent(rs.getString("factor_code"), k -> new TreeSet<>()).add(rs.getLong("dau_id"));
        }, c.args());
        Map<String, Set<Long>> out = new LinkedHashMap<>();
        for (String code : codes) {
            Set<Long> o = byInstrument.get(code);
            if (o == null && dauIds.size() == 1) {
                o = dauIds;
            }
            if (o == null) {
                o = reported.get(code);
            }
            out.put(code, o == null || o.isEmpty() ? dauIds : o);
        }
        return out;
    }

    /** 和库里已有的比，只插入、更新、删除有变化的行。 */
    private int apply(long siteId, Instant start, Instant last, Map<String, Cell> computed, Instant now) {
        Map<String, Cell> existing = new HashMap<>();
        jdbc.query("select dau_id, factor_code, hour_at, status, reason, original_value, corrected_value, flag "
                + "from eh_validity_hour where site_id = ? and hour_at >= ? and hour_at <= ?", rs -> {
            Cell c = new Cell(rs.getLong("dau_id"), rs.getString("factor_code"), DbTimes.get(rs, "hour_at"),
                    rs.getString("status"), rs.getString("reason"), rs.getBigDecimal("original_value"),
                    rs.getBigDecimal("corrected_value"), rs.getString("flag"));
            existing.put(c.key(), c);
        }, siteId, DbTimes.toDb(start), DbTimes.toDb(last));
        List<Object[]> inserts = new ArrayList<>();
        List<Object[]> updates = new ArrayList<>();
        List<Object[]> deletes = new ArrayList<>();
        computed.forEach((key, c) -> {
            Cell old = existing.remove(key);
            if (old == null) {
                inserts.add(new Object[]{c.dauId(), c.code(), DbTimes.toDb(c.hour()), siteId, c.status(), c.reason(),
                        c.original(), c.corrected(), c.flag(), DbTimes.toDb(now)});
            } else if (!old.sameAs(c)) {
                updates.add(new Object[]{c.status(), c.reason(), c.original(), c.corrected(), c.flag(),
                        DbTimes.toDb(now), c.dauId(), c.code(), DbTimes.toDb(c.hour())});
            }
        });
        existing.values().forEach(c -> deletes.add(new Object[]{c.dauId(), c.code(), DbTimes.toDb(c.hour())}));
        // 数采仪换了站点：它在别的站点下的旧行先删掉，避免主键冲突
        if (!inserts.isEmpty()) {
            jdbc.batchUpdate("delete from eh_validity_hour where dau_id = ? and factor_code = ? and hour_at = ?",
                    inserts.stream().map(a -> new Object[]{a[0], a[1], a[2]}).toList());
            jdbc.batchUpdate("insert into eh_validity_hour (dau_id, factor_code, hour_at, site_id, status, reason, "
                    + "original_value, corrected_value, flag, calc_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", inserts);
        }
        if (!updates.isEmpty()) {
            jdbc.batchUpdate("update eh_validity_hour set status = ?, reason = ?, original_value = ?, "
                    + "corrected_value = ?, flag = ?, calc_at = ? where dau_id = ? and factor_code = ? and hour_at = ?",
                    updates);
        }
        if (!deletes.isEmpty()) {
            jdbc.batchUpdate("delete from eh_validity_hour where dau_id = ? and factor_code = ? and hour_at = ?",
                    deletes);
        }
        return inserts.size() + updates.size() + deletes.size();
    }

    /**
     * 统计数据入库后：记下要重算的站点和小时，由 {@link #flushPending} 合并处理。小时数据都触发；
     * 分钟数据只有补传、补采的触发（实时上传的分钟数据后面跟着小时数据，等小时数据到了一起算）。
     */
    @Override
    public void written(List<StatRow> changed) {
        for (StatRow r : changed) {
            if (r.siteId() == null) {
                continue;
            }
            boolean hour = r.period() == DataTables.Kind.HOUR;
            boolean lateMinute = r.period() == DataTables.Kind.MINUTE && (r.refill() || "FETCH".equals(r.source()));
            if (!hour && !lateMinute) {
                continue;
            }
            Instant h = r.dataTime().truncatedTo(ChronoUnit.HOURS);
            pending.merge(r.siteId(), new Instant[]{h, h}, (a, b) -> new Instant[]{
                    a[0].isBefore(b[0]) ? a[0] : b[0], a[1].isAfter(b[1]) ? a[1] : b[1]});
        }
    }

    @Scheduled(fixedDelay = 5_000, initialDelay = 5_000)
    public void flushPending() {
        for (Long siteId : new ArrayList<>(pending.keySet())) {
            Instant[] range = pending.remove(siteId);
            if (range == null) {
                continue;
            }
            try {
                recompute(siteId, range[0], range[1]);
            } catch (RuntimeException e) {
                log.warn("站点 {} 完整性增量重算失败：{}", siteId, e.toString());
            }
        }
    }

    /** 后台补算：最近 recalc-hours 小时，所有有在用数采仪的站点。多个平台节点时只有持有租约的节点算。 */
    @Scheduled(fixedDelay = 600_000, initialDelay = 60_000)
    public void recomputeRecent() {
        if (!leases.holds(Leases.VALIDITY)) {
            return;
        }
        Instant now = clock.instant();
        Instant from = now.minus(Duration.ofHours(props.getRecalcHours()));
        Set<Long> siteIds = daus.active().stream().map(DauCatalog.DauInfo::siteId).filter(Objects::nonNull)
                .collect(Collectors.toCollection(TreeSet::new));
        for (Long siteId : siteIds) {
            try {
                recompute(siteId, from, now);
            } catch (RuntimeException e) {
                log.warn("站点 {} 完整性补算失败：{}", siteId, e.toString());
            }
        }
    }

    // ======================= 查询 =======================

    /**
     * 一个站点一个月的汇总（按小时取各因子最差的状态计数）。
     *
     * @param validRate      有效率（%）= 有效小时（含修正）/（有效 + 无效 + 缺数）小时，停运不算；没有可算的小时为空
     * @param validHours     有效小时，含修正过的
     * @param correctedHours 其中有修正过的值的小时（最差状态是 CORRECTED）
     */
    public record SummaryRow(long siteId, String siteName, BigDecimal validRate, int validHours, int missingHours,
                             int invalidHours, int stoppedHours, int correctedHours) {
    }

    public List<SummaryRow> summary(String month, String siteType, Long orgId) {
        Instant[] range = month(month);
        DataScope scope = scopes.current();
        Specification<Site> spec = scope.<Site>spec("orgId")
                .and(Specs.eq("siteType", siteType == null || siteType.isBlank() ? null
                        : siteType.trim().toUpperCase(Locale.ROOT)))
                .and(Specs.eq("orgId", orgId));
        List<Site> list = sites.findAll(spec, Sort.by("name", "id"));
        if (list.isEmpty()) {
            return List.of();
        }
        Map<Long, int[]> counts = new HashMap<>();
        SqlConditions c = new SqlConditions().in("site_id", list.stream().map(Site::getId).toList())
                .raw("hour_at >= ?", DbTimes.toDb(range[0])).raw("hour_at < ?", DbTimes.toDb(range[1]));
        jdbc.query("select site_id, w, count(*) n from (select site_id, hour_at, max(" + SEVERITY_SQL + ") w "
                + "from eh_validity_hour" + c.where() + " group by site_id, hour_at) x group by site_id, w", rs -> {
            counts.computeIfAbsent(rs.getLong("site_id"), k -> new int[6])[rs.getInt("w")] = rs.getInt("n");
        }, c.args());
        List<SummaryRow> out = new ArrayList<>(list.size());
        for (Site s : list) {
            int[] n = counts.getOrDefault(s.getId(), new int[6]);
            int valid = n[1] + n[2];
            int base = valid + n[4] + n[5];
            out.add(new SummaryRow(s.getId(), s.getName(), percent(valid, base), valid, n[5], n[4], n[3], n[2]));
        }
        return out;
    }

    private static BigDecimal percent(int part, int base) {
        return base == 0 ? null : BigDecimal.valueOf(part * 100.0 / base).setScale(1, RoundingMode.HALF_UP);
    }

    /**
     * @param status           MISSING / INVALID / STOPPED / CORRECTED / VALID 取该小时各因子最差的；
     *                         还没到判定时间的 PENDING；已过去但不用算的（数采仪登记之前、停用、没配置因子）为空
     * @param corrected        这一小时有修正过的值
     * @param correctedFactors 修正过的因子
     */
    public record HourCell(int hour, Instant at, String status, List<String> missingFactors,
                           List<String> invalidFactors, boolean corrected, List<String> correctedFactors) {
    }

    /**
     * @param status 这一天的日数据有效性（表 G.1 / G.2：有效小时不少于应获得的 75%）：任一因子无效为 INVALID，
     *               全天停运为 STOPPED；当天还没结束为 PENDING；没有要算的小时为空
     */
    public record DayCells(LocalDate date, List<HourCell> hours, String status) {
    }

    public record Calendar(long siteId, String month, List<DayCells> days) {
    }

    private record HourRow(long dauId, String code, Instant hour, Status status) {
    }

    private List<HourRow> hourRows(long siteId, Instant from, Instant to) {
        return jdbc.query("select dau_id, factor_code, hour_at, status from eh_validity_hour where site_id = ? "
                        + "and hour_at >= ? and hour_at < ?", (rs, i) -> new HourRow(rs.getLong("dau_id"),
                        rs.getString("factor_code"), DbTimes.get(rs, "hour_at"),
                        Status.valueOf(rs.getString("status"))),
                siteId, DbTimes.toDb(from), DbTimes.toDb(to));
    }

    public Calendar calendar(long siteId, String month) {
        scopes.site(siteId);
        Instant[] range = month(month);
        YearMonth ym = YearMonth.parse(month);
        List<HourRow> rows = hourRows(siteId, range[0], range[1]);
        Map<Long, List<HourRow>> byHour = new HashMap<>();
        rows.forEach(r -> byHour.computeIfAbsent(r.hour().toEpochMilli(), k -> new ArrayList<>()).add(r));
        Map<LocalDate, Status> dayStatus = dayStatus(rows);
        Instant now = clock.instant();
        Duration grace = Duration.ofHours(1).plusMinutes(props.getGraceMinutes());
        List<DayCells> days = new ArrayList<>();
        for (int day = 1; day <= ym.lengthOfMonth(); day++) {
            LocalDate date = ym.atDay(day);
            List<HourCell> hours = new ArrayList<>(24);
            for (int h = 0; h < 24; h++) {
                Instant at = date.atTime(h, 0).atZone(zone).toInstant();
                List<HourRow> rs = byHour.get(at.toEpochMilli());
                if (rs == null || rs.isEmpty()) {
                    hours.add(new HourCell(h, at, now.isBefore(at.plus(grace)) ? PENDING : null, List.of(), List.of(),
                            false, List.of()));
                    continue;
                }
                Status worst = Status.VALID;
                Set<String> missing = new TreeSet<>();
                Set<String> invalid = new TreeSet<>();
                Set<String> corrected = new TreeSet<>();
                for (HourRow r : rs) {
                    worst = r.status().severity() > worst.severity() ? r.status() : worst;
                    switch (r.status()) {
                        case MISSING -> missing.add(r.code());
                        case INVALID -> invalid.add(r.code());
                        case CORRECTED -> corrected.add(r.code());
                        default -> {
                        }
                    }
                }
                hours.add(new HourCell(h, at, worst.name(), List.copyOf(missing), List.copyOf(invalid),
                        !corrected.isEmpty(), List.copyOf(corrected)));
            }
            Instant dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant();
            Status ds = dayStatus.get(date);
            String status = ds == null ? null : now.isBefore(dayEnd.plus(grace)) ? PENDING : ds.name();
            days.add(new DayCells(date, hours, status));
        }
        return new Calendar(siteId, month, days);
    }

    /** 每天（业务时区）的日数据有效性：先按数采仪 + 因子判，再取最差的（无效 &gt; 有效 &gt; 停运）。 */
    private Map<LocalDate, Status> dayStatus(List<HourRow> rows) {
        Map<LocalDate, Map<String, List<Status>>> grouped = new HashMap<>();
        for (HourRow r : rows) {
            LocalDate day = LocalDate.ofInstant(r.hour(), zone);
            grouped.computeIfAbsent(day, k -> new HashMap<>()).computeIfAbsent(r.dauId() + "|" + r.code(),
                    k -> new ArrayList<>()).add(r.status());
        }
        Map<LocalDate, Status> out = new HashMap<>();
        grouped.forEach((day, byFactor) -> {
            Status worst = null;
            for (List<Status> hours : byFactor.values()) {
                Status s = DayJudge.judge(hours).status();
                if (worst == null || dayRank(s) > dayRank(worst)) {
                    worst = s;
                }
            }
            out.put(day, worst);
        });
        return out;
    }

    private static int dayRank(Status s) {
        return switch (s) {
            case INVALID -> 3;
            case VALID -> 2;
            default -> 1;
        };
    }

    /**
     * 一个小时各因子的判定明细。
     *
     * @param reason     原因代码（分号连接，见 {@link HourJudge}）
     * @param reasonText 原因的文字说明（当前语言）
     */
    public record DetailRow(long dauId, String mn, String factorCode, String factorName, String status, String reason,
                            String reasonText, BigDecimal originalValue, BigDecimal correctedValue, String flag) {
    }

    public List<DetailRow> detail(long siteId, Instant hour) {
        scopes.site(siteId);
        Instant h = hour.truncatedTo(ChronoUnit.HOURS);
        Map<Long, DauCatalog.DauInfo> byId = new HashMap<>();
        daus.bySites(List.of(siteId)).forEach(d -> byId.put(d.id(), d));
        return jdbc.query("select dau_id, factor_code, status, reason, original_value, corrected_value, flag "
                + "from eh_validity_hour where site_id = ? and hour_at = ? order by factor_code, dau_id", (rs, i) -> {
            long dauId = rs.getLong("dau_id");
            DauCatalog.DauInfo d = byId.get(dauId);
            String code = rs.getString("factor_code");
            FactorCatalog.Entry f = factors.get(code, d == null ? null : d.version());
            String reason = rs.getString("reason");
            return new DetailRow(dauId, d == null ? null : d.mn(), code, f == null ? code : f.name(),
                    rs.getString("status"), reason, reasonText(reason), strip(rs.getBigDecimal("original_value")),
                    strip(rs.getBigDecimal("corrected_value")), rs.getString("flag"));
        }, siteId, DbTimes.toDb(h));
    }

    private static BigDecimal strip(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros();
    }

    /** 原因代码 → 文字：代码「名称:参数」查 platform.validity.reason.名称，查不到原样给。 */
    static String reasonText(String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        StringJoiner j = new StringJoiner(Messages.isChinese() ? "；" : "; ");
        for (String part : reason.split(";")) {
            int colon = part.indexOf(':');
            String name = colon < 0 ? part : part.substring(0, colon);
            String arg = colon < 0 ? "" : part.substring(colon + 1);
            j.add(Messages.getOrDefault("platform.validity.reason." + name, part, arg));
        }
        return j.toString();
    }

    /**
     * 有效传输率（按站点、月）。
     * <p>
     * 附录 G.1 a）只说「计算有效传输率时统计有效数据组」，没给公式（第 8 章、附录 G 都没有）。这里按污染源自动监控
     * 常用的口径：每个因子每小时一个数据组，应传的去掉停运 / 停排（含废水流量为零）；
     * 传输率 = 实际收到的 / 应传的，有效率 = 有效的（含修正）/ 实际收到的，传输有效率 = 传输率 × 有效率 = 有效的 / 应传的。
     * 日数据组按表 G.1 / G.2 的 75% 规则判，当天结束（加宽限）后才算。
     *
     * @param transmissionRate      传输率（%）
     * @param validRate             有效率（%）
     * @param transmissionValidRate 传输有效率（%）
     * @param dayValidRate          日数据有效率（%）= 有效日数据组 / 应有日数据组
     */
    public record RateView(long siteId, String month, BigDecimal transmissionRate, BigDecimal validRate,
                           BigDecimal transmissionValidRate, int expectedHours, int receivedHours, int validHours,
                           int correctedHours, int invalidHours, int missingHours, int stoppedHours, int expectedDays,
                           int validDays, BigDecimal dayValidRate, List<FactorRate> details) {
    }

    /** 单个因子的同样几项（几台数采仪报同一个因子的合在一起）。 */
    public record FactorRate(String factorCode, String factorName, BigDecimal transmissionRate, BigDecimal validRate,
                             BigDecimal transmissionValidRate, int expectedHours, int receivedHours, int validHours,
                             int correctedHours, int invalidHours, int missingHours, int stoppedHours,
                             int expectedDays, int validDays) {
    }

    public RateView rate(long siteId, String month) {
        scopes.site(siteId);
        Instant[] range = month(month);
        List<HourRow> rows = hourRows(siteId, range[0], range[1]);
        Map<Long, DauCatalog.DauInfo> byId = new HashMap<>();
        daus.bySites(List.of(siteId)).forEach(d -> byId.put(d.id(), d));
        Instant now = clock.instant();
        Duration grace = Duration.ofHours(1).plusMinutes(props.getGraceMinutes());
        // 因子 → [VALID, CORRECTED, STOPPED, INVALID, MISSING, 应有日, 有效日]（前五个按 severity 排）
        Map<String, int[]> byFactor = new TreeMap<>();
        Map<String, Map<LocalDate, List<Status>>> days = new HashMap<>();
        Map<String, String> version = new HashMap<>();
        for (HourRow r : rows) {
            byFactor.computeIfAbsent(r.code(), k -> new int[7])[r.status().severity() - 1]++;
            days.computeIfAbsent(r.code() + "|" + r.dauId(), k -> new HashMap<>())
                    .computeIfAbsent(LocalDate.ofInstant(r.hour(), zone), k -> new ArrayList<>()).add(r.status());
            DauCatalog.DauInfo d = byId.get(r.dauId());
            version.putIfAbsent(r.code(), d == null ? null : d.version());
        }
        days.forEach((key, perDay) -> {
            int[] n = byFactor.get(key.substring(0, key.indexOf('|')));
            perDay.forEach((day, hours) -> {
                Instant dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant();
                if (now.isBefore(dayEnd.plus(grace))) {
                    return;
                }
                DayJudge.Result r = DayJudge.judge(hours);
                if (r.status() != Status.STOPPED) {
                    n[5]++;
                    if (r.status() == Status.VALID) {
                        n[6]++;
                    }
                }
            });
        });
        int[] total = new int[7];
        List<FactorRate> details = new ArrayList<>();
        byFactor.forEach((code, n) -> {
            for (int i = 0; i < n.length; i++) {
                total[i] += n[i];
            }
            FactorCatalog.Entry f = factors.get(code, version.get(code));
            int valid = n[0] + n[1];
            int received = valid + n[3];
            int expected = received + n[4];
            details.add(new FactorRate(code, f == null ? code : f.name(), percent(received, expected),
                    percent(valid, received), percent(valid, expected), expected, received, valid, n[1], n[3], n[4],
                    n[2], n[5], n[6]));
        });
        int valid = total[0] + total[1];
        int received = valid + total[3];
        int expected = received + total[4];
        return new RateView(siteId, month, percent(received, expected), percent(valid, received),
                percent(valid, expected), expected, received, valid, total[1], total[3], total[4], total[2], total[5],
                total[6], percent(total[6], total[5]), details);
    }

    /** 月份（业务时区）的起止：[1 日 0 点, 下月 1 日 0 点)。 */
    private Instant[] month(String month) {
        try {
            YearMonth ym = YearMonth.parse(month);
            return new Instant[]{ym.atDay(1).atStartOfDay(zone).toInstant(),
                    ym.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant()};
        } catch (DateTimeParseException | NullPointerException e) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.validity.monthInvalid", String.valueOf(month));
        }
    }

    public record RecalcForm(@NotNull Long siteId, @NotNull Instant begin, @NotNull Instant end) {
    }

    /** 手动重算，最多 31 天。 */
    public int recalc(RecalcForm form) {
        scopes.site(form.siteId());
        if (form.end().isBefore(form.begin())) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.rangeInvalid");
        }
        if (Duration.between(form.begin(), form.end()).compareTo(Duration.ofDays(31)) > 0) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.rangeTooLong", 31);
        }
        return recompute(form.siteId(), form.begin(), form.end());
    }

    /** 站点某些小时里缺数的数采仪（补采按因子归属建任务用）：数采仪 → 缺数的小时。 */
    public Map<Long, Set<Instant>> missing(long siteId, Collection<Instant> hours) {
        Map<Long, Set<Instant>> out = new LinkedHashMap<>();
        if (hours.isEmpty()) {
            return out;
        }
        SqlConditions c = new SqlConditions().eq("site_id", siteId).eq("status", "MISSING")
                .in("hour_at", hours.stream().map(DbTimes::toDb).toList());
        jdbc.query("select distinct dau_id, hour_at from eh_validity_hour" + c.where(), rs -> {
            out.computeIfAbsent(rs.getLong("dau_id"), k -> new TreeSet<>()).add(DbTimes.get(rs, "hour_at"));
        }, c.args());
        return out;
    }

    /** 一段时间内全部缺数的（数采仪 → 小时），自动补采用。 */
    public Map<Long, Set<Instant>> missingBetween(Instant from, Instant to) {
        Map<Long, Set<Instant>> out = new LinkedHashMap<>();
        jdbc.query("select distinct dau_id, hour_at from eh_validity_hour where status = 'MISSING' and hour_at >= ? "
                + "and hour_at <= ? order by dau_id, hour_at", rs -> {
            out.computeIfAbsent(rs.getLong("dau_id"), k -> new TreeSet<>()).add(DbTimes.get(rs, "hour_at"));
        }, DbTimes.toDb(from), DbTimes.toDb(to));
        return out;
    }
}
