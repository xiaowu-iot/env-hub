package io.github.xiaowuiot.env.platform.emission;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.data.Periods;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.validity.FlagRules.Status;
import io.github.xiaowuiot.env.platform.validity.ValidityListener;
import io.github.xiaowuiot.env.platform.validity.rule.DayJudge;
import io.github.xiaowuiot.env.platform.validity.rule.HourJudge;
import io.github.xiaowuiot.env.platform.validity.rule.SourceKind;
import io.github.xiaowuiot.protocol.hj212.Hj212Factors;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 排放量（附录 D）：有效性重算完以后（{@link ValidityListener}，同一事务）按小时算、再汇总到日，存计算值和上报的 Cou。
 * 算法在 {@link EmissionCalculator}。只算废水、废气站点的主要污染物和流量。
 * <p>
 * 小时：主要污染物 = 参与统计的浓度（修正过的用修正值）× 小时水量 / 气量；流量因子另外按小时平均流量算一个小时量，
 * 和上报的累计值对照。日：按业务时区的自然日（8.1.1 f）整日），有效小时累加、废水按水量加权求日均值；
 * 当天没有有效小时时用全部无效小时算（结果标明）；停运 / 停排、流量为零的小时不参与。
 */
public class EmissionService implements ValidityListener {

    /** 小时算法：废水 D.5 / 废气浓度 × 流量 / 流量 */
    static final String WATER_HOUR = "D.5";
    static final String GAS = "GAS";
    static final String FLOW = "FLOW";
    /** 日算法：废水 D.6 日排放量 + D.7 加权日均值 */
    static final String WATER_DAY = "D.6/D.7";

    private final JdbcTemplate jdbc;
    private final DataScopes scopes;
    private final ZoneId zone;
    private final Clock clock;
    /** 版本|因子 → [浓度单位, 排放量单位] */
    private final Map<String, String[]> units = new ConcurrentHashMap<>();

    public EmissionService(JdbcTemplate jdbc, DataScopes scopes, ZoneId zone, Clock clock) {
        this.jdbc = jdbc;
        this.scopes = scopes;
        this.zone = zone;
        this.clock = clock;
    }

    // ======================= 计算 =======================

    private record HourRow(long dauId, String code, Instant hour, BigDecimal avg, BigDecimal volume,
                           String volumeSource, BigDecimal calcCou, BigDecimal reportedCou, String unit, String method,
                           String status) {
        String key() {
            return dauId + "|" + code + "|" + hour.toEpochMilli();
        }

        Object[] args(long siteId, Instant now) {
            return new Object[]{dauId, code, DbTimes.toDb(hour), siteId, avg, volume, volumeSource, calcCou,
                    reportedCou, unit, method, status, DbTimes.toDb(now)};
        }

        boolean sameAs(HourRow o) {
            return same(avg, o.avg) && same(volume, o.volume) && Objects.equals(volumeSource, o.volumeSource)
                    && same(calcCou, o.calcCou) && same(reportedCou, o.reportedCou) && Objects.equals(unit, o.unit)
                    && method.equals(o.method) && status.equals(o.status);
        }
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    @Override
    public void recomputed(SiteHours in) {
        if (in.kind() == SourceKind.OTHER) {
            return;
        }
        Instant now = clock.instant();
        String flowCode = in.kind().flowCode();
        Map<String, HourRow> computed = new LinkedHashMap<>();
        for (JudgedHour h : in.hours()) {
            HourJudge.Value flow = h.values().get(flowCode);
            String[] flowUnits = units(h.version(), flowCode);
            EmissionCalculator.Volume vol = flow == null ? new EmissionCalculator.Volume(null, null)
                    : EmissionCalculator.hourVolume(flow.avg(), flow.cou(), flowUnits[0]);
            for (HourJudge.Result r : h.results().values()) {
                if (r.status() == Status.MISSING) {
                    // 没数据的小时不出排放量行（日汇总也不用它，日数据有效性看完整性表）
                    continue;
                }
                String code = r.code();
                HourJudge.Value v = h.values().get(code);
                HourRow row;
                if (code.equals(flowCode)) {
                    BigDecimal byAvg = flow == null ? null : EmissionCalculator.volumeFromAvg(flow.avg(), flowUnits[0]);
                    row = new HourRow(h.dauId(), code, h.hour(), flow == null ? null : flow.avg(), vol.m3(),
                            vol.method(), byAvg, flow == null ? null : flow.cou(), "m3", FLOW, r.status().name());
                } else if (in.main().contains(code)) {
                    String[] u = units(h.version(), code);
                    BigDecimal conc = r.value();
                    BigDecimal calc = r.status() == Status.STOPPED && vol.m3() != null && vol.m3().signum() == 0
                            ? BigDecimal.ZERO : EmissionCalculator.hourEmission(conc, u[0], vol.m3(), u[1]);
                    row = new HourRow(h.dauId(), code, h.hour(), conc, vol.m3(), vol.method(), calc,
                            v == null ? null : v.cou(), u[1], in.kind() == SourceKind.WATER ? WATER_HOUR : GAS,
                            r.status().name());
                } else {
                    continue;
                }
                computed.put(row.key(), row);
            }
        }
        applyHours(in.siteId(), in.start(), in.last(), computed, now);
        // 涉及的自然日整天重算
        LocalDate first = LocalDate.ofInstant(in.start(), zone);
        LocalDate lastDay = LocalDate.ofInstant(in.last(), zone);
        for (LocalDate d = first; !d.isAfter(lastDay); d = d.plusDays(1)) {
            recomputeDay(in.siteId(), in.kind(), d, now);
        }
    }

    private void applyHours(long siteId, Instant start, Instant last, Map<String, HourRow> computed, Instant now) {
        Map<String, HourRow> existing = new HashMap<>();
        jdbc.query("select * from eh_emission_hour where site_id = ? and hour_at >= ? and hour_at <= ?", rs -> {
            HourRow r = new HourRow(rs.getLong("dau_id"), rs.getString("factor_code"), DbTimes.get(rs, "hour_at"),
                    rs.getBigDecimal("avg_value"), rs.getBigDecimal("volume"), rs.getString("volume_source"),
                    rs.getBigDecimal("calc_cou"), rs.getBigDecimal("reported_cou"), rs.getString("unit"),
                    rs.getString("method"), rs.getString("status"));
            existing.put(r.key(), r);
        }, siteId, DbTimes.toDb(start), DbTimes.toDb(last));
        List<Object[]> inserts = new ArrayList<>();
        List<Object[]> deletes = new ArrayList<>();
        computed.forEach((key, r) -> {
            HourRow old = existing.remove(key);
            if (old == null || !old.sameAs(r)) {
                if (old != null) {
                    deletes.add(new Object[]{r.dauId(), r.code(), DbTimes.toDb(r.hour())});
                }
                inserts.add(r.args(siteId, now));
            }
        });
        existing.values().forEach(r -> deletes.add(new Object[]{r.dauId(), r.code(), DbTimes.toDb(r.hour())}));
        // 数采仪换了站点：它在别的站点下的旧行一起删掉，避免主键冲突
        inserts.forEach(a -> deletes.add(new Object[]{a[0], a[1], a[2]}));
        if (!deletes.isEmpty()) {
            jdbc.batchUpdate("delete from eh_emission_hour where dau_id = ? and factor_code = ? and hour_at = ?",
                    deletes);
        }
        if (!inserts.isEmpty()) {
            jdbc.batchUpdate("insert into eh_emission_hour (dau_id, factor_code, hour_at, site_id, avg_value, volume, "
                    + "volume_source, calc_cou, reported_cou, unit, method, status, calc_at) "
                    + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", inserts);
        }
    }

    /** 一个站点一天的日排放量、日均值：按数采仪 + 因子汇总当天的小时行。 */
    private void recomputeDay(long siteId, SourceKind kind, LocalDate day, Instant now) {
        Instant from = day.atStartOfDay(zone).toInstant();
        Instant to = day.plusDays(1).atStartOfDay(zone).toInstant();
        Map<String, List<EmissionCalculator.HourPoint>> points = new LinkedHashMap<>();
        Map<String, String[]> meta = new HashMap<>();
        jdbc.query("select dau_id, factor_code, avg_value, volume, calc_cou, unit, method, status from "
                + "eh_emission_hour where site_id = ? and hour_at >= ? and hour_at < ? order by dau_id, factor_code, "
                + "hour_at", rs -> {
            String key = rs.getLong("dau_id") + "|" + rs.getString("factor_code");
            boolean flow = FLOW.equals(rs.getString("method"));
            BigDecimal volume = rs.getBigDecimal("volume");
            // 流量因子的「排放量」是小时水量 / 气量
            points.computeIfAbsent(key, k -> new ArrayList<>()).add(new EmissionCalculator.HourPoint(
                    rs.getBigDecimal("avg_value"), volume, flow ? volume : rs.getBigDecimal("calc_cou"),
                    Status.valueOf(rs.getString("status"))));
            meta.put(key, new String[]{rs.getString("unit"), rs.getString("method")});
        }, siteId, DbTimes.toDb(from), DbTimes.toDb(to));
        // 日数据有效性按完整性表（含缺数的小时）
        Map<String, List<Status>> statuses = new HashMap<>();
        jdbc.query("select dau_id, factor_code, status from eh_validity_hour where site_id = ? and hour_at >= ? "
                + "and hour_at < ?", rs -> {
            statuses.computeIfAbsent(rs.getLong("dau_id") + "|" + rs.getString("factor_code"),
                    k -> new ArrayList<>()).add(Status.valueOf(rs.getString("status")));
        }, siteId, DbTimes.toDb(from), DbTimes.toDb(to));
        // 上报的日数据：DataTime 落在这个业务日里的那条（设备按协议时区的 0 点报，业务时区不是北京时间时两者不相等）
        Map<String, BigDecimal[]> reported = new HashMap<>();
        jdbc.query("select dau_id, factor_code, v_avg, v_cou from eh_stat_day where site_id = ? and data_time >= ? "
                        + "and data_time < ? order by data_time",
                rs -> {
                    reported.put(rs.getLong("dau_id") + "|" + rs.getString("factor_code"),
                            new BigDecimal[]{rs.getBigDecimal("v_avg"), rs.getBigDecimal("v_cou")});
                }, siteId, DbTimes.toDb(from), DbTimes.toDb(to));
        List<Object[]> inserts = new ArrayList<>();
        points.forEach((key, list) -> {
            String[] m = meta.get(key);
            boolean flow = FLOW.equals(m[1]);
            boolean weighted = kind == SourceKind.WATER && !flow;
            EmissionCalculator.DayResult r = EmissionCalculator.day(list, weighted);
            if (r == null) {
                return;
            }
            int bar = key.indexOf('|');
            long dauId = Long.parseLong(key.substring(0, bar));
            String code = key.substring(bar + 1);
            Status st = DayJudge.judge(statuses.getOrDefault(key, List.of())).status();
            BigDecimal[] rep = reported.getOrDefault(key, new BigDecimal[2]);
            String method = flow ? FLOW : kind == SourceKind.WATER ? WATER_DAY : GAS;
            inserts.add(new Object[]{dauId, code, DbTimes.toDb(from), siteId, r.avg(), r.volume(), r.emission(),
                    rep[1], rep[0], m[0], method, r.hours(), r.fromValidData(), st.name(), DbTimes.toDb(now)});
        });
        // 和库里已有的比，只改有变化的（后台每 10 分钟补算最近两天，大多数没变）
        Map<String, Object[]> existing = new HashMap<>();
        jdbc.query("select dau_id, factor_code, avg_value, volume, calc_cou, reported_cou, reported_avg, unit, method, "
                + "hours, from_valid_data, status from eh_emission_day where site_id = ? and day_at = ?", rs -> {
            existing.put(rs.getLong("dau_id") + "|" + rs.getString("factor_code"), new Object[]{
                    rs.getBigDecimal("avg_value"), rs.getBigDecimal("volume"), rs.getBigDecimal("calc_cou"),
                    rs.getBigDecimal("reported_cou"), rs.getBigDecimal("reported_avg"), rs.getString("unit"),
                    rs.getString("method"), rs.getInt("hours"), rs.getBoolean("from_valid_data"),
                    rs.getString("status")});
        }, siteId, DbTimes.toDb(from));
        List<Object[]> changed = new ArrayList<>();
        for (Object[] a : inserts) {
            Object[] old = existing.remove(a[0] + "|" + a[1]);
            if (old == null || !sameDay(old, a)) {
                changed.add(a);
            }
        }
        List<Object[]> deletes = new ArrayList<>();
        existing.keySet().forEach(k -> {
            int bar = k.indexOf('|');
            deletes.add(new Object[]{Long.parseLong(k.substring(0, bar)), k.substring(bar + 1), DbTimes.toDb(from)});
        });
        // 有变化的先删后插；数采仪换了站点时它在别的站点下的旧行也一起删掉
        changed.forEach(a -> deletes.add(new Object[]{a[0], a[1], a[2]}));
        if (!deletes.isEmpty()) {
            jdbc.batchUpdate("delete from eh_emission_day where dau_id = ? and factor_code = ? and day_at = ?",
                    deletes);
        }
        if (!changed.isEmpty()) {
            jdbc.batchUpdate("insert into eh_emission_day (dau_id, factor_code, day_at, site_id, avg_value, volume, "
                    + "calc_cou, reported_cou, reported_avg, unit, method, hours, from_valid_data, status, calc_at) "
                    + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", changed);
        }
    }

    /** 库里的一行（avg ~ status）和新算的插入参数（下标 4 ~ 13）一样不一样。 */
    private static boolean sameDay(Object[] old, Object[] a) {
        for (int i = 0; i < old.length; i++) {
            Object x = old[i];
            Object y = a[i + 4];
            boolean eq = x instanceof BigDecimal || y instanceof BigDecimal
                    ? same((BigDecimal) x, (BigDecimal) y) : Objects.equals(x, y);
            if (!eq) {
                return false;
            }
        }
        return true;
    }

    /** 因子的 [浓度单位, 排放量单位]：先查因子字典（按版本），没有再查协议库。 */
    private String[] units(String version, String code) {
        if (code == null) {
            return new String[2];
        }
        String v = "2025".equals(version) ? "2025" : "2017";
        return units.computeIfAbsent(v + "|" + code, k -> {
            List<String[]> rows = jdbc.query("select unit, cou_unit from eh_factor where std_version = ? and code = ?",
                    (rs, i) -> new String[]{rs.getString(1), rs.getString(2)}, v, code);
            if (!rows.isEmpty() && rows.getFirst()[0] != null) {
                return rows.getFirst();
            }
            Hj212Factors.Factor f = Hj212Factors.get(code, DauCatalog.versionCode(version));
            return f == null ? new String[2] : new String[]{f.unit, f.emissionUnit};
        });
    }

    // ======================= 查询 =======================

    /**
     * 一个因子在一个时段的计算值和上报值。
     *
     * @param calcCou      计算的排放量（流量因子为水量 / 气量 m³）
     * @param reportedCou  设备上报的 Cou
     * @param unit         排放量单位
     * @param avg          参与计算的浓度（小时）/ 日均值（日）；流量因子为平均流量
     * @param method       D.5 / D.6/D.7 废水，GAS 废气（浓度 × 流量、日均值算术平均），FLOW 流量
     * @param status       有效性：小时同完整性状态；日为 VALID / INVALID / STOPPED（75% 规则）
     * @param volume       参与计算的水量 / 气量 m³
     * @param volumeSource 小时水量 / 气量的来源：COU 上报的流量累计值 / AVG 平均流量 × 1 小时（只有小时）
     * @param reportedAvg  设备上报的日均值（只有日）
     * @param hours        参与日计算的小时数（只有日）
     * @param fromValidData 日计算用的是有效小时；false 为当天没有有效小时、用全部无效数据算的（只有日）
     */
    public record FactorEmission(BigDecimal calcCou, BigDecimal reportedCou, String unit, BigDecimal avg,
                                 String method, String status, BigDecimal volume, String volumeSource,
                                 BigDecimal reportedAvg, Integer hours, Boolean fromValidData, long dauId) {
    }

    public record EmissionRow(Instant dataTime, Map<String, FactorEmission> factors) {
    }

    /**
     * 站点的排放量，一个时间点一行（新的在前），分页按时间点。几台数采仪报同一个因子时取编号小的那台。
     *
     * @param period HOUR / DAY
     */
    public PageResult<EmissionRow> page(long siteId, String period, Instant begin, Instant end, PageQuery page) {
        scopes.site(siteId);
        DataTables.Kind kind = Periods.parseStat(period);
        if (kind != DataTables.Kind.HOUR && kind != DataTables.Kind.DAY) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.periodInvalid", period);
        }
        Periods.check(begin, end, Periods.maxSpan(kind));
        boolean day = kind == DataTables.Kind.DAY;
        String table = day ? "eh_emission_day" : "eh_emission_hour";
        String col = day ? "day_at" : "hour_at";
        SqlConditions c = new SqlConditions().eq("site_id", siteId).raw(col + " >= ?", DbTimes.toDb(begin))
                .raw(col + " <= ?", DbTimes.toDb(end));
        long total = jdbc.queryForObject("select count(*) from (select distinct " + col + " from " + table + c.where()
                + ") x", Long.class, c.args());
        List<LocalDateTime> times = jdbc.query("select distinct " + col + " from " + table + c.where() + " order by "
                + col + " desc limit ? offset ?", (rs, n) -> rs.getObject(1, LocalDateTime.class),
                c.args(page.size(), page.offset()));
        if (times.isEmpty()) {
            return new PageResult<>(List.of(), total, page.page(), page.size());
        }
        Map<Instant, Map<String, FactorEmission>> rows = new LinkedHashMap<>();
        times.forEach(t -> rows.put(DbTimes.fromDb(t), new LinkedHashMap<>()));
        SqlConditions rc = new SqlConditions().eq("site_id", siteId).in(col, times);
        jdbc.query("select * from " + table + rc.where() + " order by " + col + " desc, factor_code, dau_id", rs -> {
            Map<String, FactorEmission> m = rows.get(DbTimes.get(rs, col));
            String code = rs.getString("factor_code");
            if (m == null || m.containsKey(code)) {
                return;
            }
            m.put(code, new FactorEmission(strip(rs.getBigDecimal("calc_cou")), strip(rs.getBigDecimal("reported_cou")),
                    rs.getString("unit"), strip(rs.getBigDecimal("avg_value")), rs.getString("method"),
                    rs.getString("status"), strip(rs.getBigDecimal("volume")),
                    day ? null : rs.getString("volume_source"), day ? strip(rs.getBigDecimal("reported_avg")) : null,
                    day ? rs.getInt("hours") : null, day ? rs.getBoolean("from_valid_data") : null,
                    rs.getLong("dau_id")));
        }, rc.args());
        List<EmissionRow> items = rows.entrySet().stream().map(e -> new EmissionRow(e.getKey(), e.getValue()))
                .toList();
        return new PageResult<>(items, total, page.page(), page.size());
    }

    /** 库里是 6 位小数，去掉末尾的 0。 */
    static BigDecimal strip(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }
}
