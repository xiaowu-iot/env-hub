package io.github.xiaowuiot.env.platform.backfill;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.Periods;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import io.github.xiaowuiot.env.platform.validity.ValidityService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 补采任务的建立和管理（详细设计 3.6）。下发由 {@link BackfillScheduler} 负责。
 * <p>
 * 建任务：选中的小时或时间段对齐、合并、切块（{@link BackfillPlanner}），同一数采仪同一周期已有排队或进行中的任务覆盖了的时段跳过；
 * 按站点建时，站点下几台数采仪的按完整性里缺数的那台建（分不清就每台都建）。
 */
@Slf4j
public class BackfillService {

    private final JdbcTemplate jdbc;
    private final DauCatalog daus;
    private final DataScopes scopes;
    private final ValidityService validity;
    private final ProtocolZone zone;
    private final Clock clock;
    private final BackfillProperties props;

    public BackfillService(JdbcTemplate jdbc, DauCatalog daus, DataScopes scopes, ValidityService validity,
                           ProtocolZone zone, Clock clock, BackfillProperties props) {
        this.jdbc = jdbc;
        this.daus = daus;
        this.scopes = scopes;
        this.validity = validity;
        this.zone = zone;
        this.clock = clock;
        this.props = props;
    }

    /**
     * @param hours  选中的小时（ISO），和 ranges 二选一
     * @param ranges 时间段
     */
    public record CreateForm(Long siteId, Long dauId, String period, List<Instant> hours,
                             List<BackfillPlanner.Range> ranges) {
    }

    /**
     * @param status QUEUED / RUNNING / SUCCESS / NO_DATA / FAILED / TIMEOUT / CANCELLED / EXPIRED（排队太久没发出去）
     * @param source MANUAL / AUTO
     */
    public record TaskView(long id, long dauId, String mn, Long siteId, String period, Instant beginTime,
                           Instant endTime, String status, Long commandId, int attempts, int dataCount, String source,
                           String createdBy, Instant createdAt, Instant startedAt, Instant finishedAt, String error) {
    }

    /** 页面手动建任务（要求数据范围）。超过一次的任务上限返回 400，先估算再切块。 */
    public List<Long> create(CreateForm form) {
        BackfillPlanner.Period period = BackfillPlanner.Period.parse(form.period());
        boolean byHours = form.hours() != null && !form.hours().isEmpty();
        boolean byRanges = form.ranges() != null && !form.ranges().isEmpty();
        if (!byHours && !byRanges) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.backfill.rangeRequired");
        }
        validate(period, form);
        Map<DauCatalog.DauInfo, List<BackfillPlanner.Range>> plan = new LinkedHashMap<>();
        if (form.dauId() != null) {
            DauCatalog.DauInfo d = scopes.dau(form.dauId());
            plan.put(d, merged(period, form, form.hours()));
        } else if (form.siteId() != null) {
            scopes.site(form.siteId());
            List<DauCatalog.DauInfo> ds = daus.bySites(List.of(form.siteId())).stream()
                    .filter(DauCatalog.DauInfo::active).toList();
            Map<Long, Set<Instant>> missing = byHours && ds.size() > 1
                    ? validity.missing(form.siteId(), form.hours().stream()
                    .map(h -> h.truncatedTo(java.time.temporal.ChronoUnit.HOURS)).toList()) : Map.of();
            for (DauCatalog.DauInfo d : ds) {
                if (missing.isEmpty()) {
                    plan.put(d, merged(period, form, form.hours()));
                } else if (missing.containsKey(d.id())) {
                    plan.put(d, merged(period, form, missing.get(d.id())));
                }
            }
        } else {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.targetRequired");
        }
        // 先估算块数再切：超大时间段直接 400，不在切块上耗内存和 CPU
        long estimated = plan.values().stream().mapToLong(r -> BackfillPlanner.estimate(period, r)).sum();
        int max = props.getMaxTasksPerRequest();
        if (estimated > max) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.backfill.tooMany", estimated, max);
        }
        Map<DauCatalog.DauInfo, List<BackfillPlanner.Range>> chunks = new LinkedHashMap<>();
        plan.forEach((d, ranges) -> chunks.put(d, BackfillPlanner.chunk(period, ranges)));
        return insert(period, chunks, "MANUAL", SecurityContexts.operatorName());
    }

    /** 小时、时间段的条数，每段的时间范围和跨度。 */
    private void validate(BackfillPlanner.Period period, CreateForm form) {
        if (form.hours() != null && form.hours().size() > props.getMaxHours()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.backfill.tooManyHours", props.getMaxHours());
        }
        if (form.ranges() != null && form.ranges().size() > props.getMaxRanges()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.backfill.tooManyRanges", props.getMaxRanges());
        }
        if (form.hours() != null) {
            for (Instant h : form.hours()) {
                Periods.check(h, h, null);
            }
        }
        if (form.ranges() != null && (form.hours() == null || form.hours().isEmpty())) {
            for (BackfillPlanner.Range r : form.ranges()) {
                if (r == null) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.rangeRequired");
                }
                Periods.check(r.begin(), r.end(), props.getMaxSpan().of(period));
            }
        }
    }

    /** 对齐、合并（还没切块）。 */
    private List<BackfillPlanner.Range> merged(BackfillPlanner.Period p, CreateForm form, Collection<Instant> hours) {
        List<BackfillPlanner.Range> raw = hours != null && !hours.isEmpty()
                ? BackfillPlanner.fromHours(p, hours, zone.zone()) : BackfillPlanner.align(p, form.ranges(), zone.zone());
        return BackfillPlanner.merge(p, raw);
    }

    /**
     * 自动补采：按缺数的小时给每台数采仪建小时数据的任务。不搞「全有或全无」：先去掉已有排队 / 进行中任务覆盖的时段，
     * 再按时间从近到远取，最多建一次的上限个（片区停电、运营商故障后缺数的设备很多，最需要补采的时候不能一个都不建）。
     */
    public List<Long> createAuto(Map<Long, ? extends Collection<Instant>> missing) {
        BackfillPlanner.Period p = BackfillPlanner.Period.HOUR;
        record Candidate(DauCatalog.DauInfo dau, BackfillPlanner.Range range) {
        }
        List<Candidate> candidates = new ArrayList<>();
        missing.forEach((dauId, hours) -> daus.load(dauId).filter(DauCatalog.DauInfo::active).ifPresent(d -> {
            List<Instant[]> active = active(d.id(), p);
            for (BackfillPlanner.Range r : BackfillPlanner.chunk(p, BackfillPlanner.merge(p,
                    BackfillPlanner.fromHours(p, hours, zone.zone())))) {
                if (!covered(active, r)) {
                    candidates.add(new Candidate(d, r));
                }
            }
        }));
        int max = props.getMaxTasksPerRequest();
        if (candidates.size() > max) {
            log.warn("自动补采：要建 {} 个任务，超过一次最多 {} 个，只建最近的 {} 个，其余的下次再建", candidates.size(), max,
                    max);
        }
        Map<DauCatalog.DauInfo, List<BackfillPlanner.Range>> plan = new LinkedHashMap<>();
        candidates.stream().sorted(Comparator.comparing((Candidate c) -> c.range().begin()).reversed()).limit(max)
                .forEach(c -> plan.computeIfAbsent(c.dau(), k -> new ArrayList<>()).add(c.range()));
        return insert(p, plan, "AUTO", "system");
    }

    /** 同一数采仪同一周期排队中、进行中的任务的时段。 */
    private List<Instant[]> active(long dauId, BackfillPlanner.Period period) {
        return jdbc.query("select begin_time, end_time from eh_backfill_task where dau_id = ? and period = ? "
                        + "and status in ('QUEUED', 'RUNNING')", (rs, n) -> new Instant[]{
                DbTimes.get(rs, "begin_time"), DbTimes.get(rs, "end_time")}, dauId, period.name());
    }

    private static boolean covered(List<Instant[]> active, BackfillPlanner.Range r) {
        return active.stream().anyMatch(a -> !a[0].isAfter(r.begin()) && !a[1].isBefore(r.end()));
    }

    /** 插入已经切好块、数量在上限内的任务；已有排队 / 进行中任务覆盖了的时段跳过。 */
    private List<Long> insert(BackfillPlanner.Period period, Map<DauCatalog.DauInfo, List<BackfillPlanner.Range>> plan,
                              String source, String operator) {
        Instant now = clock.instant();
        List<Long> ids = new ArrayList<>();
        plan.forEach((d, ranges) -> {
            List<Instant[]> active = active(d.id(), period);
            for (BackfillPlanner.Range r : ranges) {
                if (covered(active, r)) {
                    continue;
                }
                long id = Ids.next();
                jdbc.update("insert into eh_backfill_task (id, dau_id, site_id, period, begin_time, end_time, status, "
                                + "attempts, data_count, source, created_by, created_at) values (?, ?, ?, ?, ?, ?, 'QUEUED', 0, "
                                + "0, ?, ?, ?)", id, d.id(), d.siteId(), period.name(), DbTimes.toDb(r.begin()),
                        DbTimes.toDb(r.end()), source, operator, DbTimes.toDb(now));
                active.add(new Instant[]{r.begin(), r.end()});
                ids.add(id);
            }
        });
        return ids;
    }

    static final RowMapper<TaskView> MAPPER = (rs, n) -> new TaskView(rs.getLong("id"), rs.getLong("dau_id"),
            rs.getString("mn"), rs.getObject("site_id", Long.class), rs.getString("period"),
            DbTimes.get(rs, "begin_time"), DbTimes.get(rs, "end_time"), rs.getString("status"),
            rs.getObject("command_id", Long.class), rs.getInt("attempts"), rs.getInt("data_count"),
            rs.getString("source"), rs.getString("created_by"), DbTimes.get(rs, "created_at"),
            DbTimes.get(rs, "started_at"), DbTimes.get(rs, "finished_at"), rs.getString("error"));

    private static final String SELECT = "select t.*, d.mn from eh_backfill_task t left join eh_dau d on d.id = t.dau_id";

    public PageResult<TaskView> page(Long siteId, Long dauId, String status, PageQuery page) {
        if (dauId != null) {
            scopes.dau(dauId);
        }
        if (siteId != null) {
            scopes.site(siteId);
        }
        DataScope scope = scopes.current();
        SqlConditions c = new SqlConditions().eq("t.site_id", siteId).eq("t.dau_id", dauId)
                .eq("t.status", status == null || status.isBlank() ? null : status.trim().toUpperCase());
        if (!scope.unrestricted()) {
            c.raw(scope.orgIds().isEmpty() ? "1 = 0" : "t.site_id in (select id from eh_site where org_id in ("
                    + String.join(", ", java.util.Collections.nCopies(scope.orgIds().size(), "?")) + "))",
                    scope.orgIds().toArray());
        }
        long total = jdbc.queryForObject("select count(*) from eh_backfill_task t" + c.where(), Long.class, c.args());
        List<TaskView> items = jdbc.query(SELECT + c.where() + " order by t.created_at desc, t.id desc limit ? offset ?",
                MAPPER, c.args(page.size(), page.offset()));
        return new PageResult<>(items, total, page.page(), page.size());
    }

    private TaskView load(long id) {
        TaskView t = jdbc.query(SELECT + " where t.id = ?", MAPPER, id).stream().findFirst()
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.backfill")));
        scopes.dau(t.dauId());
        return t;
    }

    /** 取消排队或进行中的任务（已经发出去的命令不撤回，回来的数据照常入库）。 */
    public void cancel(long id) {
        load(id);
        int n = jdbc.update("update eh_backfill_task set status = 'CANCELLED', finished_at = ? where id = ? "
                + "and status in ('QUEUED', 'RUNNING')", DbTimes.toDb(clock.instant()), id);
        if (n == 0) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.backfill.notActive");
        }
    }

    /** 重试已结束（成功的除外）的任务：重新排队（排到队尾，排队时间从现在算），次数清零。 */
    public void retry(long id) {
        load(id);
        int n = jdbc.update("update eh_backfill_task set status = 'QUEUED', attempts = 0, error = null, "
                + "command_id = null, started_at = null, finished_at = null, created_at = ? where id = ? "
                + "and status in ('FAILED', 'TIMEOUT', 'NO_DATA', 'CANCELLED', 'EXPIRED')",
                DbTimes.toDb(clock.instant()), id);
        if (n == 0) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.backfill.notRetryable");
        }
    }
}
