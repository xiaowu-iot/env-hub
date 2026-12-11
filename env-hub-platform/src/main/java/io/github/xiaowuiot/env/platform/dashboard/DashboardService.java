package io.github.xiaowuiot.env.platform.dashboard;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.alarm.AlarmService;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.data.DataQueryService;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.data.SiteFactors;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.validity.ValidityProperties;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 首页概览：按当前用户的数据范围计数。报警、转发链路以后补字段。
 */
public class DashboardService {

    private final JdbcTemplate jdbc;
    private final DataTables tables;
    private final DauCatalog daus;
    private final SiteFactors siteFactors;
    private final DataQueryService data;
    private final DataScopes scopes;
    private final ValidityProperties validity;
    private final Clock clock;
    private final ZoneId zone;
    /** 报警摘要；没有报警模块或当前用户没有 alarm:view 时返回空 */
    private Supplier<AlarmService.Summary> alarms = () -> null;

    public DashboardService(JdbcTemplate jdbc, DataTables tables, DauCatalog daus, SiteFactors siteFactors,
                            DataQueryService data, DataScopes scopes, ValidityProperties validity, Clock clock,
                            ZoneId zone, Supplier<AlarmService.Summary> alarms) {
        this(jdbc, tables, daus, siteFactors, data, scopes, validity, clock, zone);
        this.alarms = alarms;
    }

    public DashboardService(JdbcTemplate jdbc, DataTables tables, DauCatalog daus, SiteFactors siteFactors,
                            DataQueryService data, DataScopes scopes, ValidityProperties validity, Clock clock,
                            ZoneId zone) {
        this.jdbc = jdbc;
        this.tables = tables;
        this.daus = daus;
        this.siteFactors = siteFactors;
        this.data = data;
        this.scopes = scopes;
        this.validity = validity;
        this.clock = clock;
        this.zone = zone;
    }

    /**
     * @param onlineRate             在线率（%，一位小数），没有数采仪时为空
     * @param todayArrivalRate       今天（业务时区）已经过去的小时里，应到的小时数据实际到了多少（%）；还没有应到的为空
     * @param arrivalByHour          今天逐小时的到达率
     * @param pendingActivationCount 待激活数，只对不受限的用户返回，受限用户为空
     * @param unregisteredCount      未登记数，同上
     * @param sites                  地图上的站点，state 同最新数据接口：OK / OVER / FLAG / OFFLINE
     * @param openAlarmCount         未处理（OPEN）的报警数；没有 alarm:view 权限时为空，下同
     * @param alarmByLevel           未处理的报警按级别：{"1": n, "2": n, "3": n}
     * @param recentAlarms           最近 10 条报警（字段同报警列表）
     */
    public record Overview(int siteCount, int dauCount, int onlineCount, BigDecimal onlineRate,
                           BigDecimal todayArrivalRate, List<HourRate> arrivalByHour, int keyExpiringCount,
                           Integer pendingActivationCount, Integer unregisteredCount, List<SiteMarker> sites,
                           List<RecentCommand> recentCommands, Integer openAlarmCount,
                           Map<Integer, Integer> alarmByLevel, List<AlarmService.AlarmView> recentAlarms) {
    }

    /** @param hour 业务时区的小时 0~23 */
    public record HourRate(int hour, BigDecimal rate, int expected, int arrived) {
    }

    public record SiteMarker(long id, String name, BigDecimal lng, BigDecimal lat, String state) {
    }

    public record RecentCommand(long id, Long dauId, String mn, Long siteId, String siteName, String cn, String cnName,
                                String status, Integer qnRtn, Integer exeRtn, String payload, int dataCount, String source,
                                String operator, Instant sentAt, Instant finishedAt) {
    }

    public Overview overview() {
        DataScope scope = scopes.current();
        List<DataQueryService.LatestSite> latest = data.latest(new DataQueryService.LatestQuery(null, null, null,
                null));
        List<SiteMarker> markers = latest.stream().map(s -> new SiteMarker(s.siteId(), s.siteName(), s.lng(), s.lat(),
                s.state())).toList();
        List<DauCatalog.DauInfo> ds = daus.inScope(scope);
        Map<Long, SiteFactors.State> states = siteFactors.states(ds.stream().map(DauCatalog.DauInfo::id).toList());
        int online = (int) states.values().stream().filter(SiteFactors.State::online).count();
        int expiring = (int) states.values().stream().filter(SiteFactors.State::keyExpiring).count();
        List<HourRate> hours = arrival(ds);
        int expected = hours.stream().mapToInt(HourRate::expected).sum();
        int arrived = hours.stream().mapToInt(HourRate::arrived).sum();
        Integer pendingActivation = null;
        Integer unregistered = null;
        if (scope.unrestricted()) {
            pendingActivation = count("ACTIVATION");
            unregistered = count("UNKNOWN");
        }
        AlarmService.Summary alarm = alarms.get();
        return new Overview(markers.size(), ds.size(), online, rate(online, ds.size()), rate(arrived, expected),
                hours, expiring, pendingActivation, unregistered, markers, recentCommands(scope),
                alarm == null ? null : alarm.openCount(), alarm == null ? null : alarm.byLevel(),
                alarm == null ? null : alarm.recent());
    }

    private int count(String kind) {
        Integer n = jdbc.queryForObject("select count(*) from eh_pending_device where kind = ? and status = 'NEW'",
                Integer.class, kind);
        return n == null ? 0 : n;
    }

    /** 今天已经过了判定时间（整点 + 宽限）的每个小时：应到 = 当时已登记的在用数采仪，到了 = 有小时数据的。 */
    private List<HourRate> arrival(List<DauCatalog.DauInfo> ds) {
        Instant now = clock.instant();
        ZonedDateTime dayStart = now.atZone(zone).truncatedTo(ChronoUnit.DAYS);
        Duration grace = Duration.ofHours(1).plusMinutes(validity.getGraceMinutes());
        List<DauCatalog.DauInfo> active = ds.stream().filter(DauCatalog.DauInfo::active).toList();
        List<Instant> hours = new ArrayList<>();
        for (ZonedDateTime h = dayStart; !now.isBefore(h.toInstant().plus(grace)) && h.getDayOfMonth()
                == dayStart.getDayOfMonth(); h = h.plusHours(1)) {
            hours.add(h.toInstant());
        }
        if (hours.isEmpty()) {
            return List.of();
        }
        Set<String> got = new HashSet<>();
        if (!active.isEmpty()) {
            Instant from = hours.getFirst();
            Instant to = hours.getLast();
            for (String table : tables.tablesBetween(DataTables.Kind.HOUR, from, to)) {
                SqlConditions c = new SqlConditions().in("dau_id", active.stream().map(DauCatalog.DauInfo::id).toList())
                        .raw("data_time >= ?", DbTimes.toDb(from)).raw("data_time <= ?", DbTimes.toDb(to));
                jdbc.query("select distinct dau_id, data_time from " + table + c.where(), rs -> {
                    got.add(rs.getLong("dau_id") + "|" + DbTimes.get(rs, "data_time").toEpochMilli());
                }, c.args());
            }
        }
        List<HourRate> out = new ArrayList<>(hours.size());
        for (Instant h : hours) {
            int expected = 0;
            int arrived = 0;
            for (DauCatalog.DauInfo d : active) {
                if (d.createdAt() != null && h.isBefore(d.createdAt().truncatedTo(ChronoUnit.HOURS))) {
                    continue;
                }
                expected++;
                if (got.contains(d.id() + "|" + h.toEpochMilli())) {
                    arrived++;
                }
            }
            out.add(new HourRate(h.atZone(zone).getHour(), rate(arrived, expected), expected, arrived));
        }
        return out;
    }

    private List<RecentCommand> recentCommands(DataScope scope) {
        SqlConditions c = new SqlConditions().scope(scope, "s.org_id");
        return jdbc.query("select r.id, r.dau_id, r.mn, r.cn, r.status, r.qn_rtn, r.exe_rtn, r.payload, r.data_count, "
                + "r.source, r.operator, r.sent_at, r.finished_at, "
                + "d.site_id, s.name site_name from eh_command_record r left join eh_dau d on d.id = r.dau_id "
                + "left join eh_site s on s.id = d.site_id" + c.where() + " order by r.sent_at desc limit 10", (rs, n) -> {
            String cn = rs.getString("cn");
            return new RecentCommand(rs.getLong("id"), rs.getObject("dau_id", Long.class), rs.getString("mn"),
                    rs.getObject("site_id", Long.class), rs.getString("site_name"), cn,
                    cn == null ? null : Messages.getOrDefault("platform.cn." + cn, cn), rs.getString("status"),
                    rs.getObject("qn_rtn", Integer.class), rs.getObject("exe_rtn", Integer.class),
                    rs.getString("payload"),
                    rs.getInt("data_count"), rs.getString("source"), rs.getString("operator"),
                    DbTimes.get(rs, "sent_at"),
                    DbTimes.get(rs, "finished_at"));
        }, c.args());
    }

    private static BigDecimal rate(int part, int total) {
        return total == 0 ? null : BigDecimal.valueOf(part * 100.0 / total).setScale(1, RoundingMode.HALF_UP);
    }
}
