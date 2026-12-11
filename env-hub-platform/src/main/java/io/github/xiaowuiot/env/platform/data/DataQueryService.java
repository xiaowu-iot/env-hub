package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.RecordStore;
import io.github.xiaowuiot.env.platform.data.store.StatRow;
import io.github.xiaowuiot.env.platform.data.store.StatStore;
import io.github.xiaowuiot.env.platform.ledger.Site;
import io.github.xiaowuiot.env.platform.ledger.SiteRepository;
import io.github.xiaowuiot.env.platform.org.OrgNames;
import io.github.xiaowuiot.env.platform.org.OrganizationRepository;
import io.github.xiaowuiot.protocol.hj212.Hj212Factors;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 监测数据查询：最新值、曲线、实时数据表、统计数据宽表、修改历史、其他数据、现场机信息。
 * 全部按数据范围（组织 → 站点）过滤；跨月 / 跨年的分表逐张查后合并，不存在的表跳过。
 */
public class DataQueryService {

    /** 曲线点数上限，超过按时间桶降采样 */
    static final int MAX_POINTS = 2000;

    private final JdbcTemplate jdbc;
    private final DataTables tables;
    private final DauCatalog daus;
    private final FactorCatalog factors;
    private final LatestValues latest;
    private final RecordStore records;
    private final SiteFactors siteFactors;
    private final DataScopes scopes;
    private final SiteRepository sites;
    private final OrganizationRepository orgs;
    private final DataProperties.QuerySpan spans;

    public DataQueryService(JdbcTemplate jdbc, DataTables tables, DauCatalog daus, FactorCatalog factors,
                            LatestValues latest, RecordStore records, SiteFactors siteFactors, DataScopes scopes,
                            SiteRepository sites, OrganizationRepository orgs, DataProperties.QuerySpan spans) {
        this.spans = spans;
        this.jdbc = jdbc;
        this.tables = tables;
        this.daus = daus;
        this.factors = factors;
        this.latest = latest;
        this.records = records;
        this.siteFactors = siteFactors;
        this.scopes = scopes;
        this.sites = sites;
        this.orgs = orgs;
    }

    // ======================= 最新值 =======================

    public record LatestQuery(List<Long> siteIds, String siteType, Long orgId, String keyword) {
    }

    /**
     * @param state OK 正常 / OVER 有超限 / FLAG 有非 N 标记 / OFFLINE 数采仪都不在线
     */
    public record LatestSite(long siteId, String siteName, String siteType, String orgName, BigDecimal lng,
                             BigDecimal lat, boolean online, String state, Instant lastDataAt, List<DauBrief> daus,
                             List<LatestFactor> factors) {
    }

    public record DauBrief(long dauId, String mn, String version, boolean encrypted, boolean online) {
    }

    /**
     * 值保留报文里的原样字符串，不丢精度。
     *
     * @param overLimit 超限：限值类型 ZS 时比折算值，只对标记 N（或没有标记）的值判断
     */
    public record LatestFactor(String factorCode, String name, String unit, String value, String zsValue, String flag,
                               boolean overLimit, BigDecimal upperLimit, BigDecimal lowerLimit, String limitType,
                               Instant dataTime, long dauId) {

        public LatestFactor {
            flag = DataFlags.safe(flag);
        }
    }

    public List<LatestSite> latest(LatestQuery q) {
        DataScope scope = scopes.current();
        Specification<Site> spec = scope.<Site>spec("orgId")
                .and(Specs.eq("siteType", q.siteType() == null || q.siteType().isBlank() ? null
                        : q.siteType().trim().toUpperCase(Locale.ROOT)))
                .and(Specs.eq("orgId", q.orgId()));
        if (q.siteIds() != null && !q.siteIds().isEmpty()) {
            spec = spec.and(Specs.in("id", q.siteIds()));
        }
        List<Site> list = sites.findAll(spec, Sort.by("name", "id"));
        return latest(list, q.keyword());
    }

    /** 给定站点（已按范围过滤）的最新值和状态。 */
    public List<LatestSite> latest(List<Site> list, String keyword) {
        if (list.isEmpty()) {
            return List.of();
        }
        Set<Long> siteIds = list.stream().map(Site::getId).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, List<DauCatalog.DauInfo>> bySite = daus.bySites(siteIds).stream()
                .collect(Collectors.groupingBy(DauCatalog.DauInfo::siteId, LinkedHashMap::new, Collectors.toList()));
        Map<Long, SiteFactors.State> states = siteFactors.states(bySite.values().stream().flatMap(List::stream)
                .map(DauCatalog.DauInfo::id).toList());
        Map<Long, Map<String, SiteFactors.Config>> configs = siteFactors.bySites(siteIds);
        OrgNames names = OrgNames.load(orgs, DataScope.ALL);
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<LatestSite> out = new ArrayList<>(list.size());
        for (Site s : list) {
            List<DauCatalog.DauInfo> ds = bySite.getOrDefault(s.getId(), List.of());
            if (kw != null && !contains(s.getName(), kw) && !contains(s.getCode(), kw)
                    && ds.stream().noneMatch(d -> contains(d.mn(), kw))) {
                continue;
            }
            out.add(latestOf(s, names.name(s.getOrgId()), ds, states, configs.getOrDefault(s.getId(), Map.of())));
        }
        return out;
    }

    private static boolean contains(String s, String kw) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(kw);
    }

    private LatestSite latestOf(Site s, String orgName, List<DauCatalog.DauInfo> ds, Map<Long, SiteFactors.State> states,
                                Map<String, SiteFactors.Config> cfg) {
        List<DauBrief> briefs = new ArrayList<>();
        Map<String, LatestFactor> byCode = new LinkedHashMap<>();
        boolean online = false;
        Instant last = null;
        for (DauCatalog.DauInfo d : ds) {
            SiteFactors.State st = states.get(d.id());
            boolean on = st != null && st.online();
            online |= on;
            String version = d.version() != null ? d.version() : st == null ? null : st.protocolVersion();
            briefs.add(new DauBrief(d.id(), d.mn(), version, st != null && st.encrypted(), on));
            // 值来自最近一条实时数据，没有实时数据时用最近一条分钟数据的均值
            LatestValues.Snapshot snap = latest.rtd(d.id());
            boolean minute = false;
            if (snap == null) {
                snap = latest.minute(d.id());
                minute = true;
            }
            if (snap == null) {
                continue;
            }
            last = last == null || snap.dataTime().isAfter(last) ? snap.dataTime() : last;
            for (Map.Entry<String, Map<String, String>> e : snap.values().entrySet()) {
                String code = e.getKey();
                if (code.isEmpty()) {
                    continue;
                }
                SiteFactors.Config c = cfg.get(code);
                if (c != null && !c.enabled()) {
                    continue;
                }
                LatestFactor prev = byCode.get(code);
                if (prev != null && !prev.dataTime().isBefore(snap.dataTime())) {
                    continue;
                }
                Map<String, String> f = e.getValue();
                String value = f.get(minute ? "Avg" : "Rtd");
                String zs = f.get(minute ? "ZsAvg" : "ZsRtd");
                String flag = f.get("Flag");
                byCode.put(code, factor(code, version, value, zs, flag, c, snap.dataTime(), d.id()));
            }
        }
        List<LatestFactor> fs = new ArrayList<>(byCode.values());
        // 配置过的因子按配置顺序（编码）排前面
        fs.sort(Comparator.comparing((LatestFactor f) -> cfg.containsKey(f.factorCode()) ? 0 : 1)
                .thenComparing(LatestFactor::factorCode));
        String state;
        if (!online) {
            state = "OFFLINE";
        } else if (fs.stream().anyMatch(LatestFactor::overLimit)) {
            state = "OVER";
        } else if (fs.stream().anyMatch(f -> f.flag() != null && !"N".equals(f.flag()))) {
            state = "FLAG";
        } else {
            state = "OK";
        }
        return new LatestSite(s.getId(), s.getName(), s.getSiteType(), orgName, s.getLng(), s.getLat(), online, state,
                last, briefs, fs);
    }

    private LatestFactor factor(String code, String version, String value, String zs, String flag,
                                SiteFactors.Config c, Instant at, long dauId) {
        FactorCatalog.Entry entry = factors.get(code, version);
        String unit = c != null && c.unit() != null ? c.unit() : entry == null ? null : entry.unit();
        boolean over = false;
        if (c != null && (flag == null || "N".equals(flag))) {
            over = c.over(StatRow.number(c.zs() ? zs : value));
        }
        return new LatestFactor(code, entry == null ? null : entry.name(), unit, value, zs, flag, over,
                c == null ? null : c.upperLimit(), c == null ? null : c.lowerLimit(),
                c == null ? null : c.limitType(), at, dauId);
    }

    // ======================= 曲线 =======================

    public record SeriesPoint(Instant t, BigDecimal v, BigDecimal min, BigDecimal max, String flag, boolean refill) {

        public SeriesPoint {
            flag = DataFlags.safe(flag);
        }
    }

    /**
     * @param downsampled 点数超过 {@value #MAX_POINTS} 时按时间桶降采样（桶内取最小、最大和最后一个值）
     */
    public record Series(String factorCode, String name, String unit, BigDecimal upperLimit, BigDecimal lowerLimit,
                         String limitType, boolean downsampled, List<SeriesPoint> points) {
    }

    public Series series(long siteId, String factorCode, String period, Instant begin, Instant end, boolean zs) {
        DataTables.Kind kind = Periods.parse(period);
        Periods.check(begin, end, Periods.maxSpan(kind));
        scopes.site(siteId);
        List<DauCatalog.DauInfo> ds = daus.bySites(List.of(siteId));
        SiteFactors.Config c = siteFactors.of(siteId).get(factorCode);
        String version = ds.isEmpty() ? null : ds.getFirst().version();
        FactorCatalog.Entry entry = factors.get(factorCode, version);
        String unit = c != null && c.unit() != null ? c.unit() : entry == null ? null : entry.unit();
        List<SeriesPoint> points = ds.isEmpty() ? List.of() : kind == DataTables.Kind.RTD
                ? rtdPoints(ids(ds), factorCode, begin, end, zs) : statPoints(kind, ids(ds), factorCode, begin, end, zs);
        boolean down = points.size() > MAX_POINTS;
        if (down) {
            points = downsample(points, begin, end, MAX_POINTS);
        }
        return new Series(factorCode, entry == null ? null : entry.name(), unit, c == null ? null : c.upperLimit(),
                c == null ? null : c.lowerLimit(), c == null ? null : c.limitType(), down, points);
    }

    private List<SeriesPoint> rtdPoints(List<Long> dauIds, String code, Instant begin, Instant end, boolean zs) {
        List<SeriesPoint> out = new ArrayList<>();
        for (String table : tables.tablesBetween(DataTables.Kind.RTD, begin, end)) {
            SqlConditions c = new SqlConditions().in("dau_id", dauIds).raw("data_time >= ?", DbTimes.toDb(begin))
                    .raw("data_time <= ?", DbTimes.toDb(end));
            jdbc.query("select data_time, refill, data_json from " + table + c.where() + " order by data_time", rs -> {
                Map<String, String> f = records.parse(rs.getString("data_json")).get(code);
                if (f != null) {
                    BigDecimal v = StatRow.number(f.get(zs ? "ZsRtd" : "Rtd"));
                    out.add(new SeriesPoint(DbTimes.get(rs, "data_time"), v, null, null, f.get("Flag"),
                            rs.getBoolean("refill")));
                }
            }, c.args());
        }
        return out;
    }

    private List<SeriesPoint> statPoints(DataTables.Kind kind, List<Long> dauIds, String code, Instant begin,
                                         Instant end, boolean zs) {
        List<SeriesPoint> out = new ArrayList<>();
        for (String table : tables.tablesBetween(kind, begin, end)) {
            SqlConditions c = new SqlConditions().in("dau_id", dauIds).eq("factor_code", code)
                    .raw("data_time >= ?", DbTimes.toDb(begin)).raw("data_time <= ?", DbTimes.toDb(end));
            jdbc.query("select data_time, v_min, v_avg, v_max, zs_min, zs_avg, zs_max, flag, refill from " + table
                    + c.where() + " order by data_time", rs -> {
                out.add(new SeriesPoint(DbTimes.get(rs, "data_time"), strip(rs.getBigDecimal(zs ? "zs_avg" : "v_avg")),
                        strip(rs.getBigDecimal(zs ? "zs_min" : "v_min")), strip(rs.getBigDecimal(zs ? "zs_max" : "v_max")),
                        rs.getString("flag"), rs.getBoolean("refill")));
            }, c.args());
        }
        return out;
    }

    /**
     * 按时间等分成 {@code buckets} 个桶，每个非空桶出一个点：时间和值取桶内最后一个，最小、最大取桶内的极值
     * （统计数据用各点的最小、最大值，实时数据用值本身），标记取最后一个，有补传就算补传。
     */
    static List<SeriesPoint> downsample(List<SeriesPoint> points, Instant begin, Instant end, int buckets) {
        long span = Math.max(1, Duration.between(begin, end).toMillis());
        double width = (double) span / buckets;
        List<SeriesPoint> out = new ArrayList<>(buckets);
        int i = 0;
        while (i < points.size()) {
            long idx = bucket(points.get(i).t(), begin, width, buckets);
            BigDecimal min = null;
            BigDecimal max = null;
            boolean refill = false;
            SeriesPoint lastPoint = null;
            while (i < points.size()
                    && bucket(points.get(i).t(), begin, width, buckets) == idx) {
                SeriesPoint p = points.get(i++);
                min = least(min, p.min() != null ? p.min() : p.v());
                max = most(max, p.max() != null ? p.max() : p.v());
                refill |= p.refill();
                lastPoint = p;
            }
            out.add(new SeriesPoint(lastPoint.t(), lastPoint.v(), min, max, lastPoint.flag(), refill));
        }
        return out;
    }

    /** 落在第几个桶；结束时刻那一点并进最后一个桶。 */
    private static long bucket(Instant t, Instant begin, double width, int buckets) {
        return Math.min(buckets - 1, Math.max(0, (long) ((t.toEpochMilli() - begin.toEpochMilli()) / width)));
    }

    private static BigDecimal least(BigDecimal a, BigDecimal b) {
        return a == null ? b : b == null ? a : a.min(b);
    }

    private static BigDecimal most(BigDecimal a, BigDecimal b) {
        return a == null ? b : b == null ? a : a.max(b);
    }

    // ======================= 实时数据表 =======================

    public record RtdRow(Instant dataTime, Instant receivedAt, long dauId, String mn, boolean refill,
                         Map<String, Map<String, String>> values) {
    }

    public PageResult<RtdRow> rtd(Long siteId, Long dauId, Instant begin, Instant end, PageQuery page) {
        Periods.check(begin, end, spans.getRtd());
        List<DauCatalog.DauInfo> ds = scopes.target(siteId, dauId);
        if (ds.isEmpty()) {
            return PageResult.empty(page.page(), page.size());
        }
        Map<Long, String> mns = ds.stream().collect(Collectors.toMap(DauCatalog.DauInfo::id,
                d -> d.mn() == null ? "" : d.mn()));
        SqlConditions c = range(ids(ds), begin, end);
        return pageAcross(tables.tablesBetween(DataTables.Kind.RTD, begin, end).reversed(), page, new TablePage<>() {
            @Override
            public long count(String table) {
                return jdbc.queryForObject("select count(*) from " + table + c.where(), Long.class, c.args());
            }

            @Override
            public List<RtdRow> fetch(String table, long offset, int limit) {
                return jdbc.query("select dau_id, data_time, received_at, refill, data_json from " + table + c.where()
                        + " order by data_time desc, dau_id limit ? offset ?", (rs, n) -> new RtdRow(
                        DbTimes.get(rs, "data_time"), DbTimes.get(rs, "received_at"), rs.getLong("dau_id"),
                        mns.get(rs.getLong("dau_id")), rs.getBoolean("refill"),
                        records.parse(rs.getString("data_json"))), c.args(limit, offset));
            }
        });
    }

    // ======================= 统计数据宽表 =======================

    /**
     * 一个因子在一个时段的统计值。
     *
     * @param source        UPLOAD 主动上传 / FETCH 补采回包
     * @param revisionCount 被覆盖修改过几次，大于 0 时可以查修改历史
     */
    public record StatCell(BigDecimal min, BigDecimal avg, BigDecimal max, BigDecimal cou, BigDecimal zsMin,
                           BigDecimal zsAvg, BigDecimal zsMax, String flag, String eflag, boolean refill,
                           String source, int revisionCount, long dauId) {
    }

    public record StatTableRow(Instant dataTime, Map<String, StatCell> factors) {
    }

    public PageResult<StatTableRow> stat(String period, Long siteId, Long dauId, List<String> factorCodes,
                                         Instant begin, Instant end, PageQuery page) {
        DataTables.Kind kind = Periods.parseStat(period);
        Periods.check(begin, end, spans.of(kind));
        List<DauCatalog.DauInfo> ds = scopes.target(siteId, dauId);
        if (ds.isEmpty()) {
            return PageResult.empty(page.page(), page.size());
        }
        SqlConditions c = range(ids(ds), begin, end);
        if (factorCodes != null && !factorCodes.isEmpty()) {
            c.in("factor_code", factorCodes);
        }
        // 分页按时间点：先取这一页的时间点，再取这些时间点的全部因子
        return pageAcross(tables.tablesBetween(kind, begin, end).reversed(), page, new TablePage<>() {
            @Override
            public long count(String table) {
                return jdbc.queryForObject("select count(*) from (select distinct data_time from " + table + c.where()
                        + ") x", Long.class, c.args());
            }

            @Override
            public List<StatTableRow> fetch(String table, long offset, int limit) {
                List<java.time.LocalDateTime> times = jdbc.query("select distinct data_time from " + table + c.where()
                                + " order by data_time desc limit ? offset ?",
                        (rs, n) -> rs.getObject("data_time", java.time.LocalDateTime.class), c.args(limit, offset));
                if (times.isEmpty()) {
                    return List.of();
                }
                Map<Instant, Map<String, StatCell>> rows = new LinkedHashMap<>();
                for (java.time.LocalDateTime t : times) {
                    rows.put(DbTimes.fromDb(t), new LinkedHashMap<>());
                }
                SqlConditions rc = new SqlConditions().in("dau_id", ids(ds)).in("data_time", times);
                if (factorCodes != null && !factorCodes.isEmpty()) {
                    rc.in("factor_code", factorCodes);
                }
                jdbc.query("select * from " + table + rc.where() + " order by data_time desc, factor_code", rs -> {
                    StatRow r = StatStore.read(rs, kind);
                    Map<String, StatCell> m = rows.get(r.dataTime());
                    if (m != null) {
                        m.put(r.factorCode(), cell(r, rs.getInt("revision_count")));
                    }
                }, rc.args());
                return rows.entrySet().stream().map(e -> new StatTableRow(e.getKey(), e.getValue())).toList();
            }
        });
    }

    static StatCell cell(StatRow r, int revisions) {
        BigDecimal[] v = r.values();
        return new StatCell(strip(v[0]), strip(v[1]), strip(v[2]), strip(v[3]), strip(v[4]), strip(v[5]),
                strip(v[6]), r.flag(), r.eflag(), r.refill(), r.source(), revisions, r.dauId());
    }

    /** 库里是 6 位小数，去掉末尾的 0（12.500000 → 12.5）。 */
    static BigDecimal strip(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    // ======================= 修改历史 =======================

    /**
     * 一次被覆盖前的值。
     *
     * @param revisedAt    被覆盖的时间
     * @param source       旧值的来源；newSource、newCommandId 是覆盖它的那次
     */
    public record Revision(Instant revisedAt, Instant receivedAt, BigDecimal min, BigDecimal avg, BigDecimal max,
                           BigDecimal cou, BigDecimal zsMin, BigDecimal zsAvg, BigDecimal zsMax, String flag,
                           String eflag, boolean refill, String source, Long commandId, String newSource,
                           Long newCommandId) {
    }

    public List<Revision> revisions(long dauId, String factorCode, String period, Instant dataTime) {
        DataTables.Kind kind = Periods.parseStat(period);
        scopes.dau(dauId);
        return jdbc.query("select * from eh_stat_revision where dau_id = ? and factor_code = ? and data_time = ? "
                + "and period = ? order by revised_at desc, id desc", (rs, n) -> {
            StatRow r = StatStore.read(rs, kind);
            BigDecimal[] v = r.values();
            return new Revision(DbTimes.get(rs, "revised_at"), r.receivedAt(), strip(v[0]), strip(v[1]), strip(v[2]),
                    strip(v[3]), strip(v[4]), strip(v[5]), strip(v[6]), r.flag(), r.eflag(), r.refill(), r.source(),
                    r.commandId(), rs.getString("new_source"), rs.getObject("new_command_id", Long.class));
        }, dauId, factorCode, DbTimes.toDb(dataTime), kind.name());
    }

    // ======================= 其他数据、现场机信息 =======================

    public record OtherRow(Instant dataTime, Instant receivedAt, boolean refill, Map<String, Map<String, String>> values) {
    }

    public PageResult<OtherRow> other(String cn, long dauId, Instant begin, Instant end, PageQuery page) {
        Periods.check(begin, end, spans.getOther());
        scopes.dau(dauId);
        SqlConditions c = range(List.of(dauId), begin, end).eq("cn", cn);
        long total = jdbc.queryForObject("select count(*) from eh_other_data" + c.where(), Long.class, c.args());
        List<OtherRow> items = jdbc.query("select data_time, received_at, refill, data_json from eh_other_data"
                        + c.where() + " order by data_time desc limit ? offset ?",
                (rs, n) -> new OtherRow(DbTimes.get(rs, "data_time"), DbTimes.get(rs, "received_at"),
                        rs.getBoolean("refill"), records.parse(rs.getString("data_json"))),
                c.args(page.size(), page.offset()));
        return new PageResult<>(items, total, page.page(), page.size());
    }

    /**
     * @param type   LOG / STATE / PARAM / SN
     * @param infoName 按数采仪的协议版本解释（同一个 i 编码在 2017 和 2025 含义可能不同）
     */
    public record SiteInfoRow(Instant dataTime, Instant receivedAt, String cn, String type, String polId,
                              String infoId, String infoName, String value, String unit) {
    }

    public PageResult<SiteInfoRow> siteInfo(long dauId, String type, Instant begin, Instant end, PageQuery page) {
        if (begin != null && end != null) {
            Periods.check(begin, end, spans.getOther());
        }
        DauCatalog.DauInfo dau = scopes.dau(dauId);
        int version = dau.versionCode();
        SqlConditions c = new SqlConditions().eq("dau_id", dauId)
                .eq("info_type", type == null || type.isBlank() ? null : type.trim().toUpperCase(Locale.ROOT));
        if (begin != null) {
            c.raw("data_time >= ?", DbTimes.toDb(begin));
        }
        if (end != null) {
            c.raw("data_time <= ?", DbTimes.toDb(end));
        }
        long total = jdbc.queryForObject("select count(*) from eh_site_info" + c.where(), Long.class, c.args());
        boolean en = !Messages.isChinese();
        List<SiteInfoRow> items = jdbc.query("select * from eh_site_info" + c.where()
                + " order by data_time desc, id desc limit ? offset ?", (rs, n) -> {
            String infoId = rs.getString("info_id");
            String infoType = rs.getString("info_type");
            String name;
            String unit = null;
            if ("SN".equals(infoType)) {
                name = Messages.get("platform.data.deviceSn");
            } else {
                Hj212Factors.Factor f = Hj212Factors.get(infoId, version);
                name = f == null ? null : en && f.nameEn != null && !f.nameEn.isBlank() ? f.nameEn : f.name;
                unit = f == null ? null : f.unit;
            }
            return new SiteInfoRow(DbTimes.get(rs, "data_time"), DbTimes.get(rs, "received_at"), rs.getString("cn"),
                    infoType, rs.getString("pol_id"), infoId, name, rs.getString("info_value"), unit);
        }, c.args(page.size(), page.offset()));
        return new PageResult<>(items, total, page.page(), page.size());
    }

    // ======================= 工具 =======================

    static List<Long> ids(Collection<DauCatalog.DauInfo> ds) {
        return ds.stream().map(DauCatalog.DauInfo::id).toList();
    }

    static SqlConditions range(List<Long> dauIds, Instant begin, Instant end) {
        return new SqlConditions().in("dau_id", dauIds).raw("data_time >= ?", DbTimes.toDb(begin))
                .raw("data_time <= ?", DbTimes.toDb(end));
    }

    /** 跨分表分页的一张表：条数、取一段。 */
    interface TablePage<T> {
        long count(String table);

        List<T> fetch(String table, long offset, int limit);
    }

    /**
     * 跨多张分表分页：表按新到旧排好，先逐张数条数，再从页的起点所在的表开始取，不够的从下一张接着取。
     */
    static <T> PageResult<T> pageAcross(List<String> tablesNewestFirst, PageQuery page, TablePage<T> q) {
        long[] counts = new long[tablesNewestFirst.size()];
        long total = 0;
        for (int i = 0; i < counts.length; i++) {
            counts[i] = q.count(tablesNewestFirst.get(i));
            total += counts[i];
        }
        long skip = page.offset();
        int need = page.size();
        List<T> out = new ArrayList<>(need);
        for (int i = 0; i < counts.length && need > 0; i++) {
            if (skip >= counts[i]) {
                skip -= counts[i];
                continue;
            }
            int take = (int) Math.min(need, counts[i] - skip);
            out.addAll(q.fetch(tablesNewestFirst.get(i), skip, take));
            need -= take;
            skip = 0;
        }
        return new PageResult<>(out, total, page.page(), page.size());
    }

    /** 某些站点下全部数采仪的 ID → 档案。 */
    Map<Long, DauCatalog.DauInfo> dausOf(Collection<Long> siteIds) {
        return daus.bySites(siteIds).stream().collect(Collectors.toMap(DauCatalog.DauInfo::id, Function.identity(),
                (a, b) -> a, LinkedHashMap::new));
    }
}
