package io.github.xiaowuiot.env.ai.patrol;

import io.github.xiaowuiot.env.ai.assist.AiNarrator;
import io.github.xiaowuiot.env.ai.assist.Level;
import io.github.xiaowuiot.env.ai.assist.Narration;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.core.ops.LinkStatusProvider;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 运维值守：定时（{@code eh.ai.patrol.cron}，默认每天 8:30）巡检在线率、离线设备、密钥、时钟、缺数、转发链路和积压、
 * 未处理报警、待激活 / 未登记设备，每条发现给处置建议，等人确认或忽略（记操作人）。
 * <ul>
 *   <li>判断全靠规则（{@link PatrolRules}），不依赖 AI 总开关；配了模型时附一段讲解</li>
 *   <li>巡检按系统范围采集（全平台），查看时按查看人的数据范围过滤发现、汇总在线率；不受限的用户看全部和讲解</li>
 *   <li>多个 platform 节点时由 {@link PatrolRunGuard} 决定这次是不是本节点跑</li>
 * </ul>
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class PatrolService {

    static final String TASK = "ai-patrol";
    private static final Pattern DURATION = Pattern.compile("(\\d+)([mh])");
    private static final Pattern INSTANT = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T[0-9:.]+Z");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
    };
    private static final TypeReference<List<PatrolRules.OrgOnline>> ONLINE = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final PatrolProperties props;
    private final ObjectProvider<LinkStatusProvider> links;
    private final ObjectProvider<SessionRegistry> sessions;
    private final DataTables tables;
    private final DataScopes scopes;
    private final AiNarrator narrator;
    private final PatrolRunGuard guard;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final Clock clock;
    private final ZoneId zone;
    private final int keyRemindDays;
    private final int graceMinutes;
    private final ReentrantLock running = new ReentrantLock();

    public PatrolService(JdbcTemplate jdbc, PatrolProperties props, ObjectProvider<LinkStatusProvider> links,
                         ObjectProvider<SessionRegistry> sessions, DataTables tables, DataScopes scopes,
                         AiNarrator narrator, PatrolRunGuard guard, TransactionTemplate tx, JsonMapper json, Clock clock,
                         ZoneId zone, @Value("${eh.hj212.key.remind-days:7}") int keyRemindDays,
                         @Value("${eh.validity.grace-minutes:20}") int graceMinutes) {
        this.jdbc = jdbc;
        this.props = props;
        this.links = links;
        this.sessions = sessions;
        this.tables = tables;
        this.scopes = scopes;
        this.narrator = narrator;
        this.guard = guard;
        this.tx = tx;
        this.json = json;
        this.clock = clock;
        this.zone = zone;
        this.keyRemindDays = keyRemindDays;
        this.graceMinutes = graceMinutes;
    }

    public record Target(String type, Long id, String name) {
    }

    /**
     * @param status OPEN 待处理 / CONFIRMED 已确认 / IGNORED 已忽略
     */
    public record FindingView(long id, String kind, Level level, String title, String detail, String suggestion,
                              Target target, String status, String handledBy, Instant handledAt, String remark) {
    }

    /**
     * 按查看人的数据范围汇总。
     *
     * @param onlineRate 在线率（%，一位小数），没有数采仪为空
     */
    public record Summary(int dauCount, int onlineCount, BigDecimal onlineRate, int findingCount, int errorCount,
                          int warnCount, int openCount) {
    }

    /**
     * @param trigger AUTO 定时 / MANUAL 手动
     * @param level   看得到的发现里最严重的级别
     */
    public record ReportItem(long id, Instant startedAt, Instant finishedAt, String trigger, String triggeredBy,
                             Level level, Summary summary) {
    }

    /**
     * @param narrative        讲解（模型讲的或规则拼的）；讲解覆盖全平台，受限的用户看不到，为空
     * @param narrativeByModel 讲解是不是模型给的
     */
    public record ReportView(long id, Instant startedAt, Instant finishedAt, String trigger, String triggeredBy,
                             Level level, Summary summary, List<FindingView> findings, String narrative,
                             boolean narrativeByModel) {
    }

    // ======================= 调度 =======================

    @Scheduled(cron = "${eh.ai.patrol.cron:0 30 8 * * *}", zone = "${eh.zone:Asia/Shanghai}")
    public void scheduled() {
        if (!props.isEnabled() || !guard.shouldRun(TASK)) {
            return;
        }
        if (!running.tryLock()) {
            return;
        }
        try {
            run("AUTO", "system");
        } catch (RuntimeException e) {
            log.warn("运维巡检出错", e);
        } finally {
            running.unlock();
        }
    }

    /** 立即巡检（不看定时开关和节点判断），返回报告。 */
    public ReportView runNow() {
        if (!running.tryLock()) {
            throw BizException.i18n(CommonError.CONFLICT, "ai.patrol.running");
        }
        long id;
        try {
            id = run("MANUAL", SecurityContexts.operatorName());
        } finally {
            running.unlock();
        }
        return get(id);
    }

    long run(String trigger, String by) {
        Instant started = clock.instant();
        PatrolRules.Snapshot snapshot = collect(started);
        List<PatrolRules.Finding> findings = PatrolRules.evaluate(snapshot, thresholds());
        List<PatrolRules.OrgOnline> online = PatrolRules.online(snapshot);
        Locale locale = Messages.defaultLocale();
        Narration n = Narration.of(narrator, AiNarrator.PATROL, narrateFacts(online, findings, locale), locale,
                () -> ruleText(online, findings, locale));
        long id = Ids.next();
        Instant finished = clock.instant();
        Level level = findings.stream().map(PatrolRules.Finding::level).reduce(Level.OK, Level::max);
        tx.executeWithoutResult(s -> {
            jdbc.update("insert into eh_ai_patrol_report (id, started_at, finished_at, trigger_type, triggered_by, level, "
                            + "finding_count, metrics, narrative, narrative_by_model, created_at) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", id, DbTimes.toDb(started),
                    DbTimes.toDb(finished), trigger, by, level.name(), findings.size(), json.writeValueAsString(online),
                    n.text(), n.byModel(), DbTimes.toDb(finished));
            List<Object[]> rows = new ArrayList<>();
            for (PatrolRules.Finding f : findings) {
                rows.add(new Object[]{Ids.next(), id, f.kind(), f.level().name(), f.targetType(), f.targetId(),
                        cut(f.targetName(), 128), f.orgId(), json.writeValueAsString(f.params()),
                        DbTimes.toDb(finished)});
            }
            if (!rows.isEmpty()) {
                jdbc.batchUpdate("insert into eh_ai_patrol_finding (id, report_id, kind, level, target_type, target_id, "
                        + "target_name, org_id, params, status, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?)",
                        rows);
            }
        });
        long serious = findings.stream().filter(f -> f.level() != Level.OK).count();
        if (serious > 0) {
            log.info("运维巡检完成，发现 {} 个问题", serious);
        }
        return id;
    }

    PatrolRules.Thresholds thresholds() {
        return new PatrolRules.Thresholds(props.getOfflineMinutes(), props.getOnlineRateMin(), props.getMissingHours(),
                props.getBacklog(), keyRemindDays, props.getClockOffsetSeconds(), Math.max(1, props.getMaxPerKind()));
    }

    /** 交给讲解的内容：全平台的在线情况和发现（文字按平台默认语言）。 */
    private Map<String, Object> narrateFacts(List<PatrolRules.OrgOnline> online, List<PatrolRules.Finding> findings,
                                             Locale locale) {
        int total = online.stream().mapToInt(PatrolRules.OrgOnline::total).sum();
        int on = online.stream().mapToInt(PatrolRules.OrgOnline::online).sum();
        List<Map<String, Object>> list = new ArrayList<>();
        for (PatrolRules.Finding f : findings) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", f.kind());
            m.put("level", f.level());
            m.put("title", text(locale, f.kind(), "title", f.params()));
            m.put("detail", text(locale, f.kind(), "detail", f.params()));
            m.put("suggestion", text(locale, f.kind(), "suggestion", f.params()));
            list.add(m);
        }
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("dauCount", total);
        facts.put("onlineCount", on);
        facts.put("findings", list);
        return facts;
    }

    private String ruleText(List<PatrolRules.OrgOnline> online, List<PatrolRules.Finding> findings, Locale locale) {
        Summary s = summary(online, findings.stream().map(f -> new Row(f.level(), f.orgId(), "OPEN")).toList(),
                DataScope.ALL);
        StringBuilder sb = new StringBuilder(Messages.get(locale, "ai.patrol.summary", String.valueOf(s.dauCount()),
                String.valueOf(s.onlineCount()), s.onlineRate() == null ? "-" : s.onlineRate().toPlainString(),
                String.valueOf(s.errorCount()), String.valueOf(s.warnCount())));
        int i = 1;
        for (PatrolRules.Finding f : findings) {
            if (f.level() == Level.OK || i > 20) {
                continue;
            }
            sb.append('\n').append(i++).append(". ").append(text(locale, f.kind(), "title", f.params()));
        }
        return sb.toString();
    }

    // ======================= 采集 =======================

    PatrolRules.Snapshot collect(Instant now) {
        return new PatrolRules.Snapshot(now, daus(now), orgs(), forwards(now), alarms(), pending());
    }

    private List<PatrolRules.Dau> daus(Instant now) {
        Map<Long, int[]> hours = hourCoverage(now);
        SessionRegistry registry = sessions.getIfAvailable();
        return jdbc.query("select d.id, d.mn, d.site_id, s.name site_name, s.org_id, d.created_at, st.online, st.last_seen, "
                + "st.decrypt_failed_at, st.clock_offset_ms, k.expires_at from eh_dau d "
                + "left join eh_site s on s.id = d.site_id left join eh_device_state st on st.dau_id = d.id "
                + "left join eh_dau_key k on k.dau_id = d.id and k.kind = 'CURRENT' "
                + "where d.status = 'ACTIVE' and d.mn is not null order by d.id", (rs, n) -> {
            long id = rs.getLong("id");
            String mn = rs.getString("mn");
            boolean online = rs.getBoolean("online");
            Instant lastSeen = DbTimes.get(rs, "last_seen");
            // 同一进程里有接入层时，在线取实时的（库里的状态每几秒才写一次）
            if (registry != null) {
                online = registry.isOnline(mn);
            }
            int[] h = hours.getOrDefault(id, new int[2]);
            return new PatrolRules.Dau(id, mn, rs.getObject("site_id", Long.class), rs.getString("site_name"),
                    rs.getObject("org_id", Long.class), DbTimes.get(rs, "created_at"), online, lastSeen,
                    DbTimes.get(rs, "expires_at"), DbTimes.get(rs, "decrypt_failed_at"),
                    rs.getObject("clock_offset_ms", Long.class), h[0], h[1]);
        });
    }

    /**
     * 最近 24 小时（已经过了判定时间的整点）每台在用数采仪应到、实到的小时数据数。
     */
    private Map<Long, int[]> hourCoverage(Instant now) {
        Instant last = now.minus(Duration.ofHours(1)).minus(Duration.ofMinutes(graceMinutes)).truncatedTo(ChronoUnit.HOURS);
        Instant first = last.minus(Duration.ofHours(23));
        Map<Long, Instant> created = new HashMap<>();
        jdbc.query("select id, created_at from eh_dau where status = 'ACTIVE' and mn is not null",
                rs -> {
                    created.put(rs.getLong("id"), DbTimes.get(rs, "created_at"));
                });
        Map<Long, Set<Instant>> got = new HashMap<>();
        for (String table : tables.tablesBetween(DataTables.Kind.HOUR, first, last)) {
            jdbc.query("select distinct dau_id, data_time from " + table + " where data_time >= ? and data_time <= ?",
                    rs -> {
                        got.computeIfAbsent(rs.getLong("dau_id"), k -> new HashSet<>()).add(DbTimes.get(rs, "data_time"));
                    }, DbTimes.toDb(first), DbTimes.toDb(last));
        }
        Map<Long, int[]> out = new HashMap<>();
        created.forEach((id, at) -> {
            Instant from = at == null ? first : at.truncatedTo(ChronoUnit.HOURS).isAfter(first)
                    ? at.truncatedTo(ChronoUnit.HOURS).plus(Duration.ofHours(1)) : first;
            int expected = 0;
            int arrived = 0;
            Set<Instant> mine = got.getOrDefault(id, Set.of());
            for (Instant h = from; !h.isAfter(last); h = h.plus(Duration.ofHours(1))) {
                expected++;
                if (mine.contains(h)) {
                    arrived++;
                }
            }
            out.put(id, new int[]{expected, arrived});
        });
        return out;
    }

    private List<PatrolRules.Org> orgs() {
        return jdbc.query("select id, name from eh_org", (rs, n) -> new PatrolRules.Org(rs.getLong("id"),
                rs.getString("name")));
    }

    /** 转发目标：链路状态读各模块提供的 {@link LinkStatusProvider}；积压、死信读转发队列（没装互联模块时没有这张表）。 */
    private List<PatrolRules.Forward> forwards(Instant now) {
        Map<String, long[]> counts = new HashMap<>();
        try {
            jdbc.query("select target_id, status, count(*) n from eh_forward_outbox where status in ('PENDING', 'FAILED') "
                    + "group by target_id, status", rs -> {
                counts.computeIfAbsent(String.valueOf(rs.getLong("target_id")), k -> new long[2])[0] += rs.getLong("n");
            });
            jdbc.query("select target_id, count(*) n from eh_forward_outbox where status = 'DEAD' and updated_at >= ? "
                    + "group by target_id", rs -> {
                counts.computeIfAbsent(String.valueOf(rs.getLong("target_id")), k -> new long[2])[1] += rs.getLong("n");
            }, DbTimes.toDb(now.minus(Duration.ofHours(24))));
        } catch (DataAccessException e) {
            log.debug("读转发队列失败（可能没有装互联模块）：{}", e.toString());
        }
        Map<String, PatrolRules.Forward> out = new LinkedHashMap<>();
        links.orderedStream().forEach(p -> {
            try {
                for (LinkStatus l : p.links()) {
                    if ("forward".equals(l.category())) {
                        long[] c = counts.getOrDefault(l.id(), new long[2]);
                        out.put(l.id(), new PatrolRules.Forward(l.id(), l.name(), l.state(), l.detail(), c[0], c[1]));
                    }
                }
            } catch (RuntimeException e) {
                log.debug("读链路状态失败：{}", e.toString());
            }
        });
        // 链路状态不在本节点（互联模块在别的节点）时，只按队列判断积压和死信
        if (!counts.isEmpty()) {
            Map<String, String> names = new HashMap<>();
            try {
                jdbc.query("select id, name from eh_forward_target", rs -> {
                    names.put(String.valueOf(rs.getLong("id")), rs.getString("name"));
                });
            } catch (DataAccessException e) {
                log.debug("读转发目标失败：{}", e.toString());
            }
            counts.forEach((id, c) -> out.putIfAbsent(id, new PatrolRules.Forward(id, names.getOrDefault(id, id),
                    null, null, c[0], c[1])));
        }
        return List.copyOf(out.values());
    }

    private List<PatrolRules.OrgAlarms> alarms() {
        return jdbc.query("select org_id, count(*) n, sum(case when alarm_level = 3 then 1 else 0 end) severe, "
                + "min(first_at) oldest from eh_alarm where status = 'OPEN' group by org_id", (rs, n) ->
                new PatrolRules.OrgAlarms(rs.getObject("org_id", Long.class), rs.getInt("n"), rs.getInt("severe"),
                        DbTimes.get(rs, "oldest")));
    }

    private List<PatrolRules.Pending> pending() {
        int limit = Math.max(1, props.getMaxPerKind()) + 1;
        List<PatrolRules.Pending> out = new ArrayList<>();
        for (String kind : List.of("ACTIVATION", "UNKNOWN")) {
            out.addAll(jdbc.query("select id, kind, mn, hw_sn, last_seen, remote_addr from eh_pending_device "
                    + "where kind = ? and status = 'NEW' order by last_seen desc limit ?", (rs, n) ->
                    new PatrolRules.Pending(rs.getLong("id"), rs.getString("kind"), rs.getString("mn"),
                            rs.getString("hw_sn"), DbTimes.get(rs, "last_seen"), rs.getString("remote_addr")),
                    kind, limit));
        }
        return out;
    }

    // ======================= 查看 =======================

    private record Row(Level level, Long orgId, String status) {
    }

    public PageResult<ReportItem> page(PageQuery page) {
        DataScope scope = scopes.current();
        Long total = jdbc.queryForObject("select count(*) from eh_ai_patrol_report", Long.class);
        List<Map<String, Object>> reports = jdbc.queryForList("select id, started_at, finished_at, trigger_type, "
                + "triggered_by, metrics from eh_ai_patrol_report order by started_at desc, id desc limit ? offset ?",
                page.size(), page.offset());
        Map<Long, List<Row>> rows = new HashMap<>();
        if (!reports.isEmpty()) {
            List<Long> ids = reports.stream().map(r -> ((Number) r.get("id")).longValue()).toList();
            SqlConditions c = new SqlConditions().in("report_id", ids);
            jdbc.query("select report_id, level, org_id, status from eh_ai_patrol_finding" + c.where(), rs -> {
                rows.computeIfAbsent(rs.getLong("report_id"), k -> new ArrayList<>()).add(new Row(
                        Level.valueOf(rs.getString("level")), rs.getObject("org_id", Long.class), rs.getString("status")));
            }, c.args());
        }
        List<ReportItem> items = new ArrayList<>();
        for (Map<String, Object> r : reports) {
            long id = ((Number) r.get("id")).longValue();
            List<Row> visible = rows.getOrDefault(id, List.of()).stream().filter(x -> scope.allows(x.orgId())).toList();
            Summary s = summary(online((String) r.get("metrics")), visible, scope);
            items.add(new ReportItem(id, instant(r.get("started_at")), instant(r.get("finished_at")),
                    (String) r.get("trigger_type"), (String) r.get("triggered_by"), maxLevel(visible), s));
        }
        return new PageResult<>(items, total == null ? 0 : total, page.page(), page.size());
    }

    public ReportView get(long id) {
        DataScope scope = scopes.current();
        Map<String, Object> r = jdbc.queryForList("select * from eh_ai_patrol_report where id = ?", id).stream()
                .findFirst().orElseThrow(() -> BizException.notFound(Messages.get("ai.patrol.report")));
        List<FindingView> findings = new ArrayList<>();
        List<Row> rows = new ArrayList<>();
        jdbc.query("select * from eh_ai_patrol_finding where report_id = ? order by id", rs -> {
            Long org = rs.getObject("org_id", Long.class);
            if (!scope.allows(org)) {
                return;
            }
            Level level = Level.valueOf(rs.getString("level"));
            rows.add(new Row(level, org, rs.getString("status")));
            findings.add(view(rs.getLong("id"), rs.getString("kind"), level, rs.getString("params"),
                    rs.getString("target_type"), rs.getObject("target_id", Long.class), rs.getString("target_name"),
                    rs.getString("status"), rs.getString("handled_by"), DbTimes.get(rs, "handled_at"),
                    rs.getString("remark")));
        }, id);
        findings.sort((a, b) -> b.level().ordinal() - a.level().ordinal());
        boolean all = scope.unrestricted();
        return new ReportView(id, instant(r.get("started_at")), instant(r.get("finished_at")),
                (String) r.get("trigger_type"), (String) r.get("triggered_by"), maxLevel(rows),
                summary(online((String) r.get("metrics")), rows, scope), findings,
                all ? (String) r.get("narrative") : null, all && Boolean.TRUE.equals(r.get("narrative_by_model")));
    }

    /** 确认或忽略一条发现（只能处理一次）。 */
    public FindingView handle(long findingId, boolean confirm, String remark) {
        DataScope scope = scopes.current();
        Map<String, Object> f = jdbc.queryForList("select * from eh_ai_patrol_finding where id = ?", findingId).stream()
                .findFirst().orElseThrow(() -> BizException.notFound(Messages.get("ai.patrol.finding")));
        Long org = f.get("org_id") == null ? null : ((Number) f.get("org_id")).longValue();
        if (!scope.allows(org)) {
            throw BizException.notFound(Messages.get("ai.patrol.finding"));
        }
        String status = confirm ? "CONFIRMED" : "IGNORED";
        String by = SecurityContexts.operatorName();
        Instant now = clock.instant();
        int n = jdbc.update("update eh_ai_patrol_finding set status = ?, handled_by = ?, handled_at = ?, remark = ? "
                + "where id = ? and status = 'OPEN'", status, by, DbTimes.toDb(now), cut(remark, 255), findingId);
        if (n == 0) {
            throw BizException.i18n(CommonError.CONFLICT, "ai.patrol.handled");
        }
        return view(findingId, (String) f.get("kind"), Level.valueOf((String) f.get("level")), (String) f.get("params"),
                (String) f.get("target_type"), f.get("target_id") == null ? null : ((Number) f.get("target_id")).longValue(),
                (String) f.get("target_name"), status, by, now, cut(remark, 255));
    }

    private FindingView view(long id, String kind, Level level, String params, String targetType, Long targetId,
                             String targetName, String status, String handledBy, Instant handledAt, String remark) {
        List<String> p = json.readValue(params, STRINGS);
        Locale locale = Messages.locale();
        return new FindingView(id, kind, level, text(locale, kind, "title", p), text(locale, kind, "detail", p),
                text(locale, kind, "suggestion", p), targetType == null ? null : new Target(targetType, targetId,
                targetName), status, handledBy, handledAt, remark);
    }

    /** 渲染发现的文字：参数里的时长（5h、30m）、时间（ISO）按语言和业务时区换成好读的写法。 */
    String text(Locale locale, String kind, String part, List<String> params) {
        Object[] args = params.stream().map(x -> readable(locale, x)).toArray();
        if ("MORE".equals(kind) && args.length > 0) {
            // 「还有 N 条」的第一个参数是类型编码，换成类型的名称
            args[0] = Messages.get(locale, "ai.patrol.kind." + params.getFirst());
        }
        String key = "ai.patrol." + kind + "." + part;
        String s = Messages.get(locale, key, args);
        return key.equals(s) ? null : s;
    }

    private String readable(Locale locale, String v) {
        if (v == null) {
            return "-";
        }
        Matcher d = DURATION.matcher(v);
        if (d.matches()) {
            return Messages.get(locale, d.group(2).equals("h") ? "ai.patrol.unit.hour" : "ai.patrol.unit.min", d.group(1));
        }
        if (INSTANT.matcher(v).matches()) {
            try {
                return TIME.format(Instant.parse(v).atZone(zone));
            } catch (RuntimeException e) {
                return v;
            }
        }
        return v;
    }

    private Summary summary(List<PatrolRules.OrgOnline> online, List<Row> rows, DataScope scope) {
        int total = 0;
        int on = 0;
        for (PatrolRules.OrgOnline o : online) {
            if (scope.allows(o.orgId())) {
                total += o.total();
                on += o.online();
            }
        }
        BigDecimal rate = total == 0 ? null : BigDecimal.valueOf(on * 100.0 / total).setScale(1, RoundingMode.HALF_UP);
        int errors = (int) rows.stream().filter(x -> x.level() == Level.ERROR).count();
        int warns = (int) rows.stream().filter(x -> x.level() == Level.WARN).count();
        int open = (int) rows.stream().filter(x -> x.level() != Level.OK && "OPEN".equals(x.status())).count();
        return new Summary(total, on, rate, rows.size(), errors, warns, open);
    }

    private List<PatrolRules.OrgOnline> online(String metrics) {
        return metrics == null || metrics.isBlank() ? List.of() : json.readValue(metrics, ONLINE);
    }

    private static Level maxLevel(List<Row> rows) {
        return rows.stream().map(Row::level).reduce(Level.OK, Level::max);
    }

    // ======================= 清理 =======================

    /** 清理过期的巡检报告。定时清理统一由平台的保留期任务按表名做，这里留给手动调用。 */
    public void purge() {
        if (props.getRetentionDays() <= 0) {
            return;
        }
        try {
            var before = DbTimes.toDb(clock.instant().minus(Duration.ofDays(props.getRetentionDays())));
            Integer n = tx.execute(s -> {
                jdbc.update("delete from eh_ai_patrol_finding where report_id in "
                        + "(select id from eh_ai_patrol_report where started_at < ?)", before);
                return jdbc.update("delete from eh_ai_patrol_report where started_at < ?", before);
            });
            if (n != null && n > 0) {
                log.info("清理 {} 天前的巡检报告 {} 份", props.getRetentionDays(), n);
            }
        } catch (RuntimeException e) {
            log.warn("清理巡检报告失败：{}", e.toString());
        }
    }

    private static Instant instant(Object v) {
        if (v instanceof java.time.LocalDateTime t) {
            return DbTimes.fromDb(t);
        }
        if (v instanceof java.sql.Timestamp t) {
            return DbTimes.fromDb(t.toLocalDateTime());
        }
        return null;
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
