package io.github.xiaowuiot.env.platform.validity;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.data.DataHook;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.data.SiteFactors;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.StatRow;
import io.github.xiaowuiot.env.platform.ledger.Site;
import io.github.xiaowuiot.env.platform.ledger.SiteRepository;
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
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 数据完整性（简化版有效性，详细设计 4.5；附录 G 完整算法和 8.1.1 修正以后补）。
 * <p>
 * 站点因子配置里启用的因子，每台数采仪每小时一个状态：有小时数据按标记判定（{@link FlagRules}），
 * 一小时过去 {@code grace-minutes} 还没有小时数据、数采仪在用的算缺数（MISSING）；数采仪登记之前、停用时的小时不算。
 * <p>
 * 什么时候算：小时数据入库后增量重算那一小时；后台每 10 分钟补算最近 48 小时；补采完成后重算对应时段；页面可以手动重算。
 * 站点有几台数采仪时，因子归哪台：监测设备台账里挂在哪台就是哪台；只有一台就是它；都没登记时看这段时间谁报了这个因子，
 * 谁都没报就每台都算。
 */
@Slf4j
public class ValidityService implements DataHook {

    public static final String PENDING = "PENDING";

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
    /** 等着增量重算的：站点 → [最早小时, 最晚小时] */
    private final Map<Long, Instant[]> pending = new ConcurrentHashMap<>();
    private final Map<Long, Object> locks = new ConcurrentHashMap<>();

    public ValidityService(JdbcTemplate jdbc, DataTables tables, DauCatalog daus, SiteFactors siteFactors,
                           DataScopes scopes, SiteRepository sites, ValidityProperties props, Clock clock, ZoneId zone,
                           TransactionTemplate tx) {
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
    }

    // ======================= 计算 =======================

    private record Cell(long dauId, String code, Instant hour, String status, String reason) {
        String key() {
            return dauId + "|" + code + "|" + hour.toEpochMilli();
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
        List<DauCatalog.DauInfo> ds = daus.bySites(List.of(siteId));
        Set<String> codes = siteFactors.of(siteId).values().stream().filter(SiteFactors.Config::enabled)
                .map(SiteFactors.Config::factorCode).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, Cell> computed = new LinkedHashMap<>();
        if (!ds.isEmpty() && !codes.isEmpty()) {
            Map<Long, DauCatalog.DauInfo> byId = new HashMap<>();
            ds.forEach(d -> byId.put(d.id(), d));
            // 小时数据的标记：数采仪|因子|小时 → 标记（没有标记存空串）
            Map<String, String> flags = new HashMap<>();
            Map<String, Set<Long>> reported = new HashMap<>();
            for (String table : tables.tablesBetween(DataTables.Kind.HOUR, start, last)) {
                SqlConditions c = new SqlConditions().in("dau_id", byId.keySet()).in("factor_code", codes)
                        .raw("data_time >= ?", DbTimes.toDb(start)).raw("data_time <= ?", DbTimes.toDb(last));
                jdbc.query("select dau_id, factor_code, data_time, flag from " + table + c.where(), rs -> {
                    long dauId = rs.getLong("dau_id");
                    String code = rs.getString("factor_code");
                    String flag = rs.getString("flag");
                    flags.put(dauId + "|" + code + "|" + DbTimes.get(rs, "data_time").toEpochMilli(),
                            flag == null ? "" : flag);
                    reported.computeIfAbsent(code, k -> new HashSet<>()).add(dauId);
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
            Duration grace = Duration.ofHours(1).plusMinutes(props.getGraceMinutes());
            for (String code : codes) {
                for (long dauId : owners.get(code)) {
                    DauCatalog.DauInfo d = byId.get(dauId);
                    Instant registered = d.createdAt() == null ? null : d.createdAt().truncatedTo(ChronoUnit.HOURS);
                    for (Instant h = start; !h.isAfter(last); h = h.plus(Duration.ofHours(1))) {
                        if (registered != null && h.isBefore(registered)) {
                            continue;
                        }
                        String flag = flags.get(dauId + "|" + code + "|" + h.toEpochMilli());
                        Cell cell;
                        if (flag != null) {
                            FlagRules.Status st = FlagRules.of(flag.isEmpty() ? null : flag, d.version());
                            cell = new Cell(dauId, code, h, st.name(), flag.isEmpty() ? null : "Flag=" + flag);
                        } else if (d.active() && !now.isBefore(h.plus(grace))) {
                            cell = new Cell(dauId, code, h, FlagRules.Status.MISSING.name(), "NO_DATA");
                        } else {
                            continue;
                        }
                        computed.put(cell.key(), cell);
                    }
                }
            }
        }
        return apply(siteId, start, last, computed, now);
    }

    /** 因子归哪几台数采仪。 */
    private Map<String, Set<Long>> owners(Set<Long> dauIds, Set<String> codes, Map<String, Set<Long>> reported) {
        Map<String, Set<Long>> byInstrument = new HashMap<>();
        SqlConditions c = new SqlConditions().in("dau_id", dauIds).in("factor_code", codes);
        jdbc.query("select dau_id, factor_code from eh_instrument" + c.where(), rs -> {
            byInstrument.computeIfAbsent(rs.getString("factor_code"), k -> new TreeSet<>()).add(rs.getLong("dau_id"));
        }, c.args());
        Map<String, Set<Long>> out = new HashMap<>();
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
        jdbc.query("select dau_id, factor_code, hour_at, status, reason from eh_validity_hour where site_id = ? "
                + "and hour_at >= ? and hour_at <= ?", rs -> {
            Cell c = new Cell(rs.getLong("dau_id"), rs.getString("factor_code"), DbTimes.get(rs, "hour_at"),
                    rs.getString("status"), rs.getString("reason"));
            existing.put(c.key(), c);
        }, siteId, DbTimes.toDb(start), DbTimes.toDb(last));
        List<Object[]> inserts = new ArrayList<>();
        List<Object[]> updates = new ArrayList<>();
        List<Object[]> deletes = new ArrayList<>();
        computed.forEach((key, c) -> {
            Cell old = existing.remove(key);
            if (old == null) {
                inserts.add(new Object[]{c.dauId(), c.code(), DbTimes.toDb(c.hour()), siteId, c.status(), c.reason(),
                        DbTimes.toDb(now)});
            } else if (!old.status().equals(c.status()) || !java.util.Objects.equals(old.reason(), c.reason())) {
                updates.add(new Object[]{c.status(), c.reason(), DbTimes.toDb(now), c.dauId(), c.code(),
                        DbTimes.toDb(c.hour())});
            }
        });
        existing.values().forEach(c -> deletes.add(new Object[]{c.dauId(), c.code(), DbTimes.toDb(c.hour())}));
        // 数采仪换了站点：它在别的站点下的旧行先删掉，避免主键冲突
        if (!inserts.isEmpty()) {
            jdbc.batchUpdate("delete from eh_validity_hour where dau_id = ? and factor_code = ? and hour_at = ?",
                    inserts.stream().map(a -> new Object[]{a[0], a[1], a[2]}).toList());
            jdbc.batchUpdate("insert into eh_validity_hour (dau_id, factor_code, hour_at, site_id, status, reason, "
                    + "calc_at) values (?, ?, ?, ?, ?, ?, ?)", inserts);
        }
        if (!updates.isEmpty()) {
            jdbc.batchUpdate("update eh_validity_hour set status = ?, reason = ?, calc_at = ? where dau_id = ? "
                    + "and factor_code = ? and hour_at = ?", updates);
        }
        if (!deletes.isEmpty()) {
            jdbc.batchUpdate("delete from eh_validity_hour where dau_id = ? and factor_code = ? and hour_at = ?",
                    deletes);
        }
        return inserts.size() + updates.size() + deletes.size();
    }

    /** 小时数据入库后：记下要重算的站点和小时，由 {@link #flushPending} 合并处理。 */
    @Override
    public void written(List<StatRow> changed) {
        for (StatRow r : changed) {
            if (r.period() != DataTables.Kind.HOUR || r.siteId() == null) {
                continue;
            }
            pending.merge(r.siteId(), new Instant[]{r.dataTime(), r.dataTime()}, (a, b) -> new Instant[]{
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

    /** 后台补算：最近 recalc-hours 小时，所有有在用数采仪的站点。 */
    @Scheduled(fixedDelay = 600_000, initialDelay = 60_000)
    public void recomputeRecent() {
        Instant now = clock.instant();
        Instant from = now.minus(Duration.ofHours(props.getRecalcHours()));
        Set<Long> siteIds = daus.active().stream().map(DauCatalog.DauInfo::siteId).filter(java.util.Objects::nonNull)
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
     * @param validRate 有效率（%）= 有效小时 /（有效 + 无效 + 缺数）小时，停运不算；没有可算的小时为空
     */
    public record SummaryRow(long siteId, String siteName, BigDecimal validRate, int validHours, int missingHours,
                             int invalidHours, int stoppedHours) {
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
        jdbc.query("select site_id, w, count(*) n from (select site_id, hour_at, max(case status when 'MISSING' then 4 "
                + "when 'INVALID' then 3 when 'STOPPED' then 2 else 1 end) w from eh_validity_hour" + c.where()
                + " group by site_id, hour_at) x group by site_id, w", rs -> {
            counts.computeIfAbsent(rs.getLong("site_id"), k -> new int[5])[rs.getInt("w")] = rs.getInt("n");
        }, c.args());
        List<SummaryRow> out = new ArrayList<>(list.size());
        for (Site s : list) {
            int[] n = counts.getOrDefault(s.getId(), new int[5]);
            int base = n[1] + n[3] + n[4];
            BigDecimal rate = base == 0 ? null : BigDecimal.valueOf(n[1] * 100.0 / base).setScale(1,
                    RoundingMode.HALF_UP);
            out.add(new SummaryRow(s.getId(), s.getName(), rate, n[1], n[4], n[3], n[2]));
        }
        return out;
    }

    /**
     * @param status MISSING / INVALID / STOPPED / VALID 取该小时各因子最差的；还没到判定时间的 PENDING；
     *               已过去但不用算的（数采仪登记之前、停用、没配置因子）为空
     */
    public record HourCell(int hour, Instant at, String status, List<String> missingFactors,
                           List<String> invalidFactors) {
    }

    public record DayCells(LocalDate date, List<HourCell> hours) {
    }

    public record Calendar(long siteId, String month, List<DayCells> days) {
    }

    public Calendar calendar(long siteId, String month) {
        scopes.site(siteId);
        Instant[] range = month(month);
        YearMonth ym = YearMonth.parse(month);
        Map<Long, List<String[]>> byHour = new HashMap<>();
        jdbc.query("select factor_code, hour_at, status from eh_validity_hour where site_id = ? and hour_at >= ? "
                + "and hour_at < ?", rs -> {
            byHour.computeIfAbsent(DbTimes.get(rs, "hour_at").toEpochMilli(), k -> new ArrayList<>())
                    .add(new String[]{rs.getString("factor_code"), rs.getString("status")});
        }, siteId, DbTimes.toDb(range[0]), DbTimes.toDb(range[1]));
        Instant now = clock.instant();
        Duration grace = Duration.ofHours(1).plusMinutes(props.getGraceMinutes());
        List<DayCells> days = new ArrayList<>();
        for (int day = 1; day <= ym.lengthOfMonth(); day++) {
            LocalDate date = ym.atDay(day);
            List<HourCell> hours = new ArrayList<>(24);
            for (int h = 0; h < 24; h++) {
                Instant at = date.atTime(h, 0).atZone(zone).toInstant();
                List<String[]> rows = byHour.get(at.toEpochMilli());
                if (rows == null || rows.isEmpty()) {
                    hours.add(new HourCell(h, at, now.isBefore(at.plus(grace)) ? PENDING : null, List.of(), List.of()));
                    continue;
                }
                FlagRules.Status worst = FlagRules.Status.VALID;
                Set<String> missing = new TreeSet<>();
                Set<String> invalid = new TreeSet<>();
                for (String[] r : rows) {
                    FlagRules.Status st = FlagRules.Status.valueOf(r[1]);
                    worst = st.severity() > worst.severity() ? st : worst;
                    if (st == FlagRules.Status.MISSING) {
                        missing.add(r[0]);
                    } else if (st == FlagRules.Status.INVALID) {
                        invalid.add(r[0]);
                    }
                }
                hours.add(new HourCell(h, at, worst.name(), List.copyOf(missing), List.copyOf(invalid)));
            }
            days.add(new DayCells(date, hours));
        }
        return new Calendar(siteId, month, days);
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
