package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.model.AlarmInfo;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.FactorCatalog;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 报警查询和处置（确认 / 关闭，决策 #5：处置只到这一步）。全部按数据范围（报警所在站点的组织）过滤。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class AlarmService {

    public static final List<String> STATUSES = List.of("OPEN", "ACKED", "CLOSED");
    private static final int MAX_BATCH = 500;
    private static final String SELECT = """
            select a.id, a.rule_id, a.rule_name, a.alarm_type, a.alarm_level, a.org_id, a.site_id, s.name site_name,
                a.dau_id, a.mn, a.factor_code, a.target_name, a.alarm_value, a.limit_value, a.detail, a.first_at,
                a.last_at, a.hits, a.status, a.recovered_at, a.ack_by, a.ack_at, a.ack_remark, a.close_by, a.close_at,
                a.close_remark, d.detected_version, d.protocol_version
            from eh_alarm a left join eh_site s on s.id = a.site_id left join eh_dau d on d.id = a.dau_id""";

    /**
     * 一条报警。
     *
     * @param type        报警类型（和规则类型相同）
     * @param value       触发时的值（最近一次），标记异常时是标记
     * @param limitValue  限值（超标为限值，其他类型为规则阈值：次数、分钟、天数、百分比）
     * @param count       累计触发次数
     * @param recoveredAt 恢复时间（数据回到正常、重新上线），没恢复为空；恢复不等于关闭
     * @param remark      最近的处置备注（关闭备注优先）
     * @param targetName  和设备无关的报警（转发中断）的对象名称
     * @param detail      说明
     */
    public record AlarmView(long id, Long ruleId, String ruleName, String type, String typeName, int level,
                            Long siteId, String siteName, Long dauId, String mn, String factorCode, String factorName,
                            String value, String limitValue, Instant firstAt, Instant lastAt, int count,
                            String status, Instant recoveredAt, String ackBy, Instant ackAt, String closeBy,
                            Instant closeAt, String remark, String ackRemark, String closeRemark, String targetName,
                            String detail) {
    }

    /** 处置备注。 */
    public record HandleRequest(@Size(max = 255) String remark) {
    }

    public record BatchAckRequest(@NotEmpty @Size(max = MAX_BATCH) List<Long> ids, @Size(max = 255) String remark) {
    }

    /**
     * @param acked   这次确认了的条数
     * @param skipped 跳过的（不存在、看不到、已经确认或关闭）
     */
    public record BatchResult(int acked, int skipped) {
    }

    public record TypeCount(String type, String typeName, long count) {
    }

    public record LevelCount(int level, long count) {
    }

    public record SiteCount(Long siteId, String siteName, long count) {
    }

    /**
     * @param total  时段内产生的报警数
     * @param open   其中还没处理（OPEN）的
     * @param bySite 按站点，前 10
     */
    public record Stats(long total, long open, List<TypeCount> byType, List<LevelCount> byLevel,
                       List<SiteCount> bySite) {
    }

    /** 首页概览用。 */
    public record Summary(int openCount, Map<Integer, Integer> byLevel, List<AlarmView> recent) {
    }

    private final JdbcTemplate jdbc;
    private final DataScopes scopes;
    private final FactorCatalog factors;
    private final AlarmEngine engine;
    private final EventBus bus;
    private final Clock clock;

    public AlarmService(JdbcTemplate jdbc, DataScopes scopes, FactorCatalog factors, AlarmEngine engine, EventBus bus,
                        Clock clock) {
        this.jdbc = jdbc;
        this.scopes = scopes;
        this.factors = factors;
        this.engine = engine;
        this.bus = bus;
        this.clock = clock;
    }

    // ---------------- 查询 ----------------

    public PageResult<AlarmView> page(String status, String type, Integer level, Long siteId, Long dauId,
                                      Instant begin, Instant end, PageQuery page) {
        SqlConditions c = conditions(begin, end);
        c.eq("a.status", upper(status)).eq("a.alarm_type", upper(type)).eq("a.alarm_level", level);
        if (siteId != null) {
            scopes.site(siteId);
            c.eq("a.site_id", siteId);
        }
        if (dauId != null) {
            scopes.dau(dauId);
            c.eq("a.dau_id", dauId);
        }
        Long total = jdbc.queryForObject("select count(*) from eh_alarm a" + c.where(), Long.class, c.args());
        List<AlarmView> items = jdbc.query(SELECT + c.where() + " order by a.first_at desc, a.id desc limit ? offset ?",
                (rs, i) -> view(rs), c.args(page.size(), page.offset()));
        return new PageResult<>(items, total == null ? 0 : total, page.page(), page.size());
    }

    public AlarmView get(long id) {
        SqlConditions c = new SqlConditions().eq("a.id", id);
        AlarmView v = jdbc.query(SELECT + c.where(), (rs, i) -> rowWithOrg(rs), c.args()).stream().findFirst()
                .map(r -> {
                    if (!scopes.current().allows(r.orgId())) {
                        throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noAlarm"));
                    }
                    return r.view();
                })
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.alarm")));
        return v;
    }

    public Stats stats(Instant begin, Instant end) {
        SqlConditions c = conditions(begin, end);
        String where = c.where();
        Object[] args = c.args();
        long total = count("select count(*) from eh_alarm a" + where, args);
        SqlConditions open = conditions(begin, end).eq("a.status", "OPEN");
        long openCount = count("select count(*) from eh_alarm a" + open.where(), open.args());
        List<TypeCount> byType = jdbc.query("select a.alarm_type, count(*) n from eh_alarm a" + where
                + " group by a.alarm_type order by n desc", (rs, i) -> new TypeCount(rs.getString(1),
                typeName(rs.getString(1)), rs.getLong(2)), args);
        List<LevelCount> byLevel = jdbc.query("select a.alarm_level, count(*) n from eh_alarm a" + where
                + " group by a.alarm_level order by a.alarm_level", (rs, i) -> new LevelCount(rs.getInt(1),
                rs.getLong(2)), args);
        SqlConditions sited = conditions(begin, end).raw("a.site_id is not null");
        List<SiteCount> bySite = jdbc.query("select a.site_id, max(s.name) site_name, count(*) n from eh_alarm a "
                        + "left join eh_site s on s.id = a.site_id" + sited.where()
                        + " group by a.site_id order by n desc, a.site_id limit 10",
                (rs, i) -> new SiteCount(rs.getLong(1), rs.getString(2), rs.getLong(3)), sited.args());
        return new Stats(total, openCount, byType, byLevel, bySite);
    }

    /** 首页：未处理数、未处理按级别、最近 10 条。 */
    public Summary summary() {
        SqlConditions c = new SqlConditions().scope(scopes.current(), "a.org_id").eq("a.status", "OPEN");
        Map<Integer, Integer> byLevel = new LinkedHashMap<>();
        for (int l = 1; l <= 3; l++) {
            byLevel.put(l, 0);
        }
        int[] open = {0};
        jdbc.query("select a.alarm_level, count(*) n from eh_alarm a" + c.where() + " group by a.alarm_level", rs -> {
            int n = rs.getInt(2);
            byLevel.merge(rs.getInt(1), n, Integer::sum);
            open[0] += n;
        }, c.args());
        SqlConditions all = new SqlConditions().scope(scopes.current(), "a.org_id");
        List<AlarmView> recent = jdbc.query(SELECT + all.where() + " order by a.first_at desc, a.id desc limit 10",
                (rs, i) -> view(rs), all.args());
        return new Summary(open[0], byLevel, recent);
    }

    // ---------------- 处置 ----------------

    public void ack(long id, String remark) {
        AlarmView a = get(id);
        if (!"OPEN".equals(a.status())) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.alarm.notOpen");
        }
        if (doAck(id, remark) == 0) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.alarm.notOpen");
        }
    }

    public BatchResult batchAck(List<Long> ids, String remark) {
        DataScope scope = scopes.current();
        List<Long> distinct = ids.stream().distinct().toList();
        SqlConditions c = new SqlConditions().in("a.id", distinct).eq("a.status", "OPEN").scope(scope, "a.org_id");
        List<Long> visible = jdbc.queryForList("select a.id from eh_alarm a" + c.where(), Long.class, c.args());
        int acked = 0;
        for (Long id : visible) {
            acked += doAck(id, remark);
        }
        return new BatchResult(acked, distinct.size() - acked);
    }

    private int doAck(long id, String remark) {
        Instant now = clock.instant();
        int n = jdbc.update("update eh_alarm set status = 'ACKED', ack_by = ?, ack_at = ?, ack_remark = ?, "
                        + "updated_at = ? where id = ? and status = 'OPEN'", SecurityContexts.operatorName(),
                DbTimes.toDb(now), trim(remark), DbTimes.toDb(now), id);
        if (n > 0) {
            AlarmInfo info = engine.acked(id).map(OpenAlarm::info).orElseGet(() -> info(id, null));
            if (info != null) {
                bus.publish(new HubEvent.AlarmUpdated(info, now));
            }
        }
        return n;
    }

    public void close(long id, String remark) {
        AlarmView a = get(id);
        if ("CLOSED".equals(a.status())) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.alarm.alreadyClosed");
        }
        Instant now = clock.instant();
        int n = jdbc.update("update eh_alarm set status = 'CLOSED', close_by = ?, close_at = ?, close_remark = ?, "
                        + "updated_at = ? where id = ? and status <> 'CLOSED'", SecurityContexts.operatorName(),
                DbTimes.toDb(now), trim(remark), DbTimes.toDb(now), id);
        if (n == 0) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.alarm.alreadyClosed");
        }
        AlarmInfo info = engine.closed(id, now).map(OpenAlarm::info).orElseGet(() -> info(id, now));
        if (info != null) {
            bus.publish(new HubEvent.AlarmClosed(info, now));
        }
    }

    // ---------------- 内部 ----------------

    private SqlConditions conditions(Instant begin, Instant end) {
        SqlConditions c = new SqlConditions().scope(scopes.current(), "a.org_id");
        if (begin != null) {
            c.raw("a.first_at >= ?", DbTimes.toDb(begin));
        }
        if (end != null) {
            c.raw("a.first_at <= ?", DbTimes.toDb(end));
        }
        return c;
    }

    private long count(String sql, Object[] args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    /** 内存里没有这条（别的节点产生的、重启前已经恢复的）：按库里的组一个对外视图。 */
    private AlarmInfo info(long id, Instant closedAt) {
        return jdbc.query(SELECT + " where a.id = ?", (rs, i) -> {
            RowWithOrg r = rowWithOrg(rs);
            AlarmView v = r.view();
            DeviceRef ref = new DeviceRef(v.mn() == null ? "" : v.mn(), v.dauId(), v.siteId(),
                    v.siteName() != null ? v.siteName() : v.targetName(), r.orgId());
            Instant end = closedAt != null ? closedAt : v.recoveredAt();
            return new AlarmInfo(v.id(), ref, v.type(), v.typeName(), v.level(), v.factorCode(), v.value(),
                    v.limitValue(), v.firstAt(), end, v.detail());
        }, id).stream().findFirst().orElse(null);
    }

    private record RowWithOrg(AlarmView view, Long orgId) {
    }

    private RowWithOrg rowWithOrg(ResultSet rs) throws SQLException {
        return new RowWithOrg(view(rs), rs.getObject("org_id", Long.class));
    }

    private AlarmView view(ResultSet rs) throws SQLException {
        String type = rs.getString("alarm_type");
        String factor = rs.getString("factor_code");
        String detected = rs.getString("detected_version");
        String version = detected != null && !detected.isBlank() ? detected : rs.getString("protocol_version");
        FactorCatalog.Entry entry = factor == null ? null : factors.get(factor, version);
        String ackRemark = rs.getString("ack_remark");
        String closeRemark = rs.getString("close_remark");
        return new AlarmView(rs.getLong("id"), rs.getObject("rule_id", Long.class), rs.getString("rule_name"), type,
                typeName(type), rs.getInt("alarm_level"), rs.getObject("site_id", Long.class),
                rs.getString("site_name"), rs.getObject("dau_id", Long.class), rs.getString("mn"), factor,
                entry == null ? null : entry.name(), rs.getString("alarm_value"), rs.getString("limit_value"),
                DbTimes.get(rs, "first_at"), DbTimes.get(rs, "last_at"), rs.getInt("hits"), rs.getString("status"),
                DbTimes.get(rs, "recovered_at"), rs.getString("ack_by"), DbTimes.get(rs, "ack_at"),
                rs.getString("close_by"), DbTimes.get(rs, "close_at"),
                closeRemark != null ? closeRemark : ackRemark, ackRemark, closeRemark, rs.getString("target_name"),
                rs.getString("detail"));
    }

    static String typeName(String type) {
        return Messages.getOrDefault("platform.alarm.type." + type, type);
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : AlarmStore.cut(s.trim(), 255);
    }
}
