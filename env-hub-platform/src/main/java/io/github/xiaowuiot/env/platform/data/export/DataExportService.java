package io.github.xiaowuiot.env.platform.data.export;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.data.DataProperties;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.data.FactorCatalog;
import io.github.xiaowuiot.env.platform.data.LatestValues;
import io.github.xiaowuiot.env.platform.data.Periods;
import io.github.xiaowuiot.env.platform.data.SiteFactors;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.RecordStore;
import io.github.xiaowuiot.env.platform.data.store.StatRow;
import io.github.xiaowuiot.env.platform.data.store.StatStore;
import io.github.xiaowuiot.env.platform.ledger.Site;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 监测数据导出（CSV / xlsx）：一个数采仪、一个时间点一行，每个因子几列（实时：值、标记；统计：最小、均值、最大、累计、标记）。
 * 单次最多 {@value #MAX_ROWS} 行，超出时先报错让用户缩小范围，不会写出半个文件。
 */
public class DataExportService {

    public static final int MAX_ROWS = 100_000;

    private final JdbcTemplate jdbc;
    private final DataTables tables;
    private final DauCatalog daus;
    private final FactorCatalog factors;
    private final LatestValues latest;
    private final RecordStore records;
    private final SiteFactors siteFactors;
    private final DataScopes scopes;
    private final ZoneId zone;
    private final DataProperties props;

    public DataExportService(JdbcTemplate jdbc, DataTables tables, DauCatalog daus, FactorCatalog factors,
                             LatestValues latest, RecordStore records, SiteFactors siteFactors, DataScopes scopes,
                             ZoneId zone, DataProperties props) {
        this.props = props;
        this.jdbc = jdbc;
        this.tables = tables;
        this.daus = daus;
        this.factors = factors;
        this.latest = latest;
        this.records = records;
        this.siteFactors = siteFactors;
        this.scopes = scopes;
        this.zone = zone;
    }

    /** 导出前算好的范围：查哪些表、哪些数采仪、哪些因子列，一共多少行。 */
    public record Plan(DataTables.Kind kind, Map<Long, DauCatalog.DauInfo> daus, Map<Long, String> siteNames,
                       List<String> codes, List<String> tables, Instant begin, Instant end, long rows) {
    }

    /**
     * 校验参数和权限、数行数。超过上限抛 400，调用方此时还没往响应里写任何东西。
     */
    public Plan plan(String period, List<Long> siteIds, List<String> factorCodes, Instant begin, Instant end) {
        DataTables.Kind kind = Periods.parse(period);
        Periods.check(begin, end, props.getQueryMaxSpan().of(kind));
        if (siteIds == null || siteIds.isEmpty()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.targetRequired");
        }
        if (siteIds.size() > props.getExportMaxSites()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.exportTooManySites",
                    props.getExportMaxSites());
        }
        Map<Long, String> siteNames = new LinkedHashMap<>();
        for (Long id : new LinkedHashSet<>(siteIds)) {
            Site s = scopes.site(id);
            siteNames.put(s.getId(), s.getName());
        }
        Map<Long, DauCatalog.DauInfo> ds = new LinkedHashMap<>();
        daus.bySites(siteNames.keySet()).forEach(d -> ds.put(d.id(), d));
        List<String> list = tables.tablesBetween(kind, begin, end);
        List<String> codes = factorCodes != null && !factorCodes.isEmpty() ? List.copyOf(new LinkedHashSet<>(factorCodes))
                : defaultCodes(kind, siteNames.keySet(), ds, list, begin, end);
        long rows = 0;
        if (!ds.isEmpty()) {
            for (String table : list) {
                SqlConditions c = where(kind, ds.keySet(), factorCodes, begin, end);
                rows += kind == DataTables.Kind.RTD
                        ? jdbc.queryForObject("select count(*) from " + table + c.where(), Long.class, c.args())
                        : jdbc.queryForObject("select count(*) from (select distinct dau_id, data_time from " + table
                        + c.where() + ") x", Long.class, c.args());
            }
        }
        if (rows > MAX_ROWS) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.exportTooMany", rows, MAX_ROWS);
        }
        return new Plan(kind, ds, siteNames, codes, ds.isEmpty() ? List.of() : list, begin, end, rows);
    }

    /** 没指定因子时：站点因子配置里启用的；没配置的用数据里出现过的。 */
    private List<String> defaultCodes(DataTables.Kind kind, Set<Long> siteIds, Map<Long, DauCatalog.DauInfo> ds,
                                      List<String> list, Instant begin, Instant end) {
        Set<String> out = new TreeSet<>();
        siteFactors.bySites(siteIds).values().forEach(m -> m.values().stream().filter(SiteFactors.Config::enabled)
                .forEach(c -> out.add(c.factorCode())));
        if (!out.isEmpty() || ds.isEmpty()) {
            return List.copyOf(out);
        }
        if (kind == DataTables.Kind.RTD) {
            for (Long id : ds.keySet()) {
                LatestValues.Snapshot s = latest.rtd(id);
                if (s != null) {
                    s.values().keySet().stream().filter(k -> !k.isEmpty()).forEach(out::add);
                }
            }
        } else {
            for (String table : list) {
                SqlConditions c = where(kind, ds.keySet(), null, begin, end);
                out.addAll(jdbc.queryForList("select distinct factor_code from " + table + c.where(), String.class,
                        c.args()));
            }
        }
        return List.copyOf(out);
    }

    private static SqlConditions where(DataTables.Kind kind, Set<Long> dauIds, List<String> codes, Instant begin,
                                       Instant end) {
        SqlConditions c = new SqlConditions().in("dau_id", dauIds).raw("data_time >= ?", DbTimes.toDb(begin))
                .raw("data_time <= ?", DbTimes.toDb(end));
        if (kind != DataTables.Kind.RTD && codes != null && !codes.isEmpty()) {
            c.in("factor_code", codes);
        }
        return c;
    }

    public void write(Plan p, String format, OutputStream out) throws IOException {
        try (TabularWriter w = TabularWriter.open(format, out, zone)) {
            w.header(headers(p));
            for (String table : p.tables()) {
                SqlConditions c = where(p.kind(), p.daus().keySet(), p.codes(), p.begin(), p.end());
                if (p.kind() == DataTables.Kind.RTD) {
                    jdbc.query("select dau_id, data_time, refill, data_json from " + table + c.where()
                            + " order by data_time, dau_id", rs -> {
                        long dauId = rs.getLong("dau_id");
                        Map<String, Map<String, String>> values = records.parse(rs.getString("data_json"));
                        List<Object> row = lead(p, dauId, DbTimes.get(rs, "data_time"), rs.getBoolean("refill"));
                        for (String code : p.codes()) {
                            Map<String, String> f = values.getOrDefault(code, Map.of());
                            BigDecimal v = StatRow.number(f.get("Rtd"));
                            row.add(v != null ? plain(v) : f.get("Rtd"));
                            row.add(f.get("Flag"));
                        }
                        w.row(row);
                    }, c.args());
                } else {
                    writeStats(p, table, c, w);
                }
            }
        }
    }

    /** 统计数据按（数采仪、时间）排好序，相邻的几行（不同因子）拼成一行。 */
    private void writeStats(Plan p, String table, SqlConditions c, TabularWriter w) {
        Map<String, StatRow> group = new LinkedHashMap<>();
        long[] key = {Long.MIN_VALUE, Long.MIN_VALUE};
        jdbc.query("select * from " + table + c.where() + " order by data_time, dau_id, factor_code", rs -> {
            StatRow r = StatStore.read(rs, p.kind());
            if (r.dauId() != key[0] || r.dataTime().toEpochMilli() != key[1]) {
                flushStats(p, group, w);
                key[0] = r.dauId();
                key[1] = r.dataTime().toEpochMilli();
            }
            group.put(r.factorCode(), r);
        }, c.args());
        flushStats(p, group, w);
    }

    private void flushStats(Plan p, Map<String, StatRow> group, TabularWriter w) {
        if (group.isEmpty()) {
            return;
        }
        StatRow first = group.values().iterator().next();
        boolean refill = group.values().stream().anyMatch(StatRow::refill);
        List<Object> row = lead(p, first.dauId(), first.dataTime(), refill);
        for (String code : p.codes()) {
            StatRow r = group.get(code);
            BigDecimal[] v = r == null ? new BigDecimal[StatRow.FIELDS.size()] : r.values();
            row.add(plain(v[0]));
            row.add(plain(v[1]));
            row.add(plain(v[2]));
            row.add(plain(v[3]));
            row.add(r == null ? null : r.flag());
        }
        w.row(row);
        group.clear();
    }

    private List<Object> lead(Plan p, long dauId, Instant time, boolean refill) {
        DauCatalog.DauInfo d = p.daus().get(dauId);
        List<Object> row = new ArrayList<>();
        row.add(d == null ? null : p.siteNames().get(d.siteId()));
        row.add(d == null ? null : d.mn());
        row.add(time);
        row.add(Messages.get(refill ? "platform.data.yes" : "platform.data.no"));
        return row;
    }

    private List<String> headers(Plan p) {
        List<String> h = new ArrayList<>(List.of(Messages.get("platform.data.export.site"),
                Messages.get("platform.data.export.mn"), Messages.get("platform.data.export.dataTime"),
                Messages.get("platform.data.export.refill")));
        String version = p.daus().values().stream().map(DauCatalog.DauInfo::version).filter(v -> v != null)
                .findFirst().orElse(null);
        for (String code : p.codes()) {
            FactorCatalog.Entry e = factors.get(code, version);
            String label = e == null ? code : e.name() + "(" + code + ")";
            if (p.kind() == DataTables.Kind.RTD) {
                h.add(label + " " + Messages.get("platform.data.export.value"));
                h.add(label + " " + Messages.get("platform.data.export.flag"));
            } else {
                for (String f : new String[]{"min", "avg", "max", "cou", "flag"}) {
                    h.add(label + " " + Messages.get("platform.data.export." + f));
                }
            }
        }
        return h;
    }

    private static BigDecimal plain(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    /** 下载文件名：env-data-{周期}-{开始日期}.csv */
    public String filename(Plan p, String format) {
        String day = TabularWriter.TIME.format(p.begin().atZone(zone)).substring(0, 10);
        return "env-data-" + p.kind().name().toLowerCase(java.util.Locale.ROOT) + "-" + day + "."
                + ("xlsx".equalsIgnoreCase(format) ? "xlsx" : "csv");
    }
}
