package io.github.xiaowuiot.env.platform.backfill;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.data.DataHook;
import io.github.xiaowuiot.env.platform.lease.Leases;
import io.github.xiaowuiot.env.platform.validity.ValidityService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * 补采任务的下发（详细设计 3.6）：每台数采仪同时最多一个进行中；只在在线时发；避开整点前后；
 * 用命令网关下发 2051 / 2061 / 2031，结果按命令的最终状态落到任务上；超时的按次数重试；完成后重算那段时间的完整性。
 * <p>
 * 命令网关由接入角色提供；平台单独部署（本进程没有接入角色）时这里什么都不做，任务一直排队。
 * 多个平台节点时只有持有租约（{@link Leases#BACKFILL}）的节点下发、生成自动补采任务。
 * <p>
 * 补采回包的归属：接入层把平台提取回来的数据标成 fetched，这里按「同一数采仪、正在跑（或刚结束）的任务、周期一致、
 * DataTime 落在任务时段内」认出是哪条命令（{@link DataHook#attribute}），入库时记上命令 ID。
 */
@Slf4j
public class BackfillScheduler implements DataHook, AutoCloseable {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** 一条进行中的任务。 */
    record Running(long taskId, long dauId, Long siteId, BackfillPlanner.Period period, Instant begin, Instant end,
                   AtomicReference<Long> commandId) {
    }

    private final JdbcTemplate jdbc;
    private final Supplier<CommandGateway> gateway;
    private final ValidityService validity;
    private final BackfillService service;
    private final BackfillProperties props;
    private final ProtocolZone protocolZone;
    private final ZoneId zone;
    private final Clock clock;
    private final Leases leases;
    private final Map<Long, Running> running = new ConcurrentHashMap<>();
    /** 回包归属用：进行中的和刚结束不久的任务 */
    private final Map<Long, Running> attributions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("eh-backfill").factory());
    private volatile LocalDate autoRanOn;

    public BackfillScheduler(JdbcTemplate jdbc, Supplier<CommandGateway> gateway, ValidityService validity,
                             BackfillService service,
                             BackfillProperties props, ProtocolZone protocolZone, ZoneId zone, Clock clock,
                             Leases leases) {
        this.jdbc = jdbc;
        this.gateway = gateway;
        this.validity = validity;
        this.service = service;
        this.props = props;
        this.protocolZone = protocolZone;
        this.zone = zone;
        this.clock = clock;
        this.leases = leases;
        // 拿到租约时把上一任（进程重启前的自己，或者失联的别的节点）没跑完的任务重新排队
        leases.register(Leases.BACKFILL, held -> {
            if (held) {
                requeueRunning();
            }
        });
    }

    /** 库里是进行中、本节点却没在跑的任务：重新排队（本节点手上正在跑的不动）。 */
    private void requeueRunning() {
        try {
            List<Long> mine = running.values().stream().map(Running::taskId).toList();
            String notMine = mine.isEmpty() ? "" : " and id not in ("
                    + String.join(", ", java.util.Collections.nCopies(mine.size(), "?")) + ")";
            jdbc.update("update eh_backfill_task set status = 'QUEUED', started_at = null where status = 'RUNNING'"
                    + notMine, mine.toArray());
        } catch (RuntimeException e) {
            log.warn("恢复补采任务失败：{}", e.toString());
        }
    }

    @Scheduled(fixedDelay = 5_000, initialDelay = 10_000)
    public void scheduled() {
        if (!leases.holds(Leases.BACKFILL)) {
            return;
        }
        try {
            dispatch();
        } catch (RuntimeException e) {
            log.warn("补采下发失败：{}", e.toString());
        }
    }

    /** 一轮最多看多少台数采仪 */
    static final int DISPATCH_BATCH = 500;

    /**
     * 下发一轮：每台在线、启用、没有进行中任务的数采仪取最早排队的一个。返回这一轮发出去的任务数。
     * 发不了的设备（离线、停用、正在跑）在 SQL 里就筛掉，每台只取一条：离线设备排了再多任务也堵不住别的设备。
     */
    int dispatch() {
        expire();
        CommandGateway g = gateway.get();
        if (g == null) {
            return 0;
        }
        LocalTime local = clock.instant().atZone(protocolZone.zone()).toLocalTime();
        if (BackfillPlanner.avoid(props.getAvoidMinutes(), local)) {
            return 0;
        }
        List<Object[]> queued = jdbc.query("select t.id, t.dau_id, t.site_id, t.period, t.begin_time, t.end_time, "
                + "t.source, t.created_by, d.mn from eh_backfill_task t "
                + "join eh_dau d on d.id = t.dau_id join eh_device_state s on s.dau_id = t.dau_id "
                + "where t.status = 'QUEUED' and d.status = 'ACTIVE' and d.mn is not null and s.online = true "
                + "and not exists (select 1 from eh_backfill_task r where r.dau_id = t.dau_id and r.status = 'RUNNING') "
                + "and not exists (select 1 from eh_backfill_task e where e.dau_id = t.dau_id and e.status = 'QUEUED' "
                + "and (e.created_at < t.created_at or e.created_at = t.created_at and e.id < t.id)) "
                + "order by t.created_at, t.id limit " + DISPATCH_BATCH, (rs, n) -> new Object[]{
                rs.getLong("id"), rs.getLong("dau_id"), rs.getObject("site_id", Long.class), rs.getString("period"),
                DbTimes.get(rs, "begin_time"), DbTimes.get(rs, "end_time"), rs.getString("source"),
                rs.getString("created_by"), rs.getString("mn")});
        Map<Long, Object[]> firstPerDau = new LinkedHashMap<>();
        for (Object[] q : queued) {
            firstPerDau.putIfAbsent((Long) q[1], q);
        }
        int sent = 0;
        for (Object[] q : firstPerDau.values()) {
            if (running.containsKey((Long) q[1])) {
                continue;
            }
            if (start(g, q)) {
                sent++;
            }
        }
        return sent;
    }

    /** 排队太久（设备一直离线、停用）的任务标成 EXPIRED，可以在页面上重试。 */
    int expire() {
        Duration timeout = props.getQueueTimeout();
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return 0;
        }
        Instant now = clock.instant();
        int n = jdbc.update("update eh_backfill_task set status = 'EXPIRED', finished_at = ?, error = ? "
                + "where status = 'QUEUED' and created_at < ?", DbTimes.toDb(now), "QUEUE_TIMEOUT",
                DbTimes.toDb(now.minus(timeout)));
        if (n > 0) {
            log.info("补采任务排队超过 {}，{} 个标为过期", timeout, n);
        }
        return n;
    }

    private boolean start(CommandGateway g, Object[] q) {
        long taskId = (Long) q[0];
        long dauId = (Long) q[1];
        BackfillPlanner.Period period = BackfillPlanner.Period.valueOf((String) q[3]);
        Instant begin = (Instant) q[4];
        Instant end = (Instant) q[5];
        Instant now = clock.instant();
        int claimed = jdbc.update("update eh_backfill_task set status = 'RUNNING', attempts = attempts + 1, "
                + "started_at = ?, finished_at = null, error = null where id = ? and status = 'QUEUED'",
                DbTimes.toDb(now), taskId);
        if (claimed == 0) {
            return false;
        }
        Running r = new Running(taskId, dauId, (Long) q[2], period, begin, end, new AtomicReference<>());
        running.put(dauId, r);
        attributions.put(dauId, r);
        CommandGateway.Origin origin = "AUTO".equals(q[6]) ? CommandGateway.Origin.SYSTEM
                : new CommandGateway.Origin(CommandGateway.Source.WEB, (String) q[7]);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("BeginTime", TIME.format(begin.atZone(protocolZone.zone())));
        params.put("EndTime", TIME.format(end.atZone(protocolZone.zone())));
        CommandGateway.Submitted submitted;
        try {
            submitted = g.submit((String) q[8], period.cn, params, props.getCommandTimeout(), origin);
        } catch (BizException e) {
            running.remove(dauId);
            attributions.remove(dauId, r);
            if (e.getError() == CommonError.DEVICE_OFFLINE) {
                // 刚好掉线：退回排队，不算一次
                jdbc.update("update eh_backfill_task set status = 'QUEUED', attempts = attempts - 1, started_at = null "
                        + "where id = ? and status = 'RUNNING'", taskId);
            } else {
                finish(r, "FAILED", 0, e.getMessage());
            }
            return false;
        } catch (RuntimeException e) {
            running.remove(dauId);
            attributions.remove(dauId, r);
            finish(r, "FAILED", 0, e.toString());
            return false;
        }
        r.commandId().set(submitted.commandId());
        jdbc.update("update eh_backfill_task set command_id = ? where id = ?", submitted.commandId(), taskId);
        // 结果回调可能在接入层的 IO 线程上，写库挪到自己的线程
        submitted.result().whenCompleteAsync((res, ex) -> completed(r, res, ex), worker);
        return true;
    }

    /** 命令结束：按最终状态落任务；超时的没到次数上限就重新排队。 */
    void completed(Running r, CommandGateway.CommandResult res, Throwable ex) {
        running.remove(r.dauId(), r);
        // 回包经总线、写入队列入库要一会儿，9012 往往先到：命令结束后再留一分钟用来认领晚到的回包
        worker.schedule(() -> attributions.remove(r.dauId(), r), 60, TimeUnit.SECONDS);
        if (ex != null) {
            finish(r, "FAILED", 0, ex.getCause() != null ? ex.getCause().getMessage() : ex.getMessage());
            return;
        }
        int count = res.data().size();
        switch (res.status()) {
            case "SUCCESS" -> finish(r, "SUCCESS", count, null);
            case "NO_DATA" -> finish(r, "NO_DATA", count, null);
            case "TIMEOUT" -> {
                Integer attempts = jdbc.queryForObject("select attempts from eh_backfill_task where id = ?",
                        Integer.class, r.taskId());
                if (attempts != null && attempts < props.getMaxAttempts()) {
                    jdbc.update("update eh_backfill_task set status = 'QUEUED', data_count = ?, error = 'TIMEOUT' "
                            + "where id = ? and status = 'RUNNING'", count, r.taskId());
                } else {
                    finish(r, "TIMEOUT", count, null);
                }
            }
            default -> finish(r, "FAILED", count, res.status());
        }
    }

    private void finish(Running r, String status, int count, String error) {
        int n = jdbc.update("update eh_backfill_task set status = ?, data_count = ?, error = ?, finished_at = ? "
                        + "where id = ? and status = 'RUNNING'", status, count, cut(error),
                DbTimes.toDb(clock.instant()), r.taskId());
        if (n > 0 && r.siteId() != null && r.period() == BackfillPlanner.Period.HOUR && !"FAILED".equals(status)) {
            // 回包经总线入库还要一会儿，稍等再重算这段时间的完整性
            worker.schedule(() -> {
                try {
                    validity.recompute(r.siteId(), r.begin(), r.end());
                } catch (RuntimeException e) {
                    log.warn("补采后重算完整性失败：{}", e.toString());
                }
            }, 3, TimeUnit.SECONDS);
        }
    }

    private static String cut(String s) {
        return s == null || s.length() <= 500 ? s : s.substring(0, 500);
    }

    /** 补采回包归属到正在跑（或刚结束不到一分钟）的任务的命令。 */
    @Override
    public Long attribute(long dauId, HubEvent.Period period, Instant dataTime) {
        Running r = attributions.get(dauId);
        if (r == null || !r.period().name().equals(period.name()) || dataTime.isBefore(r.begin())
                || dataTime.isAfter(r.end())) {
            return null;
        }
        return r.commandId().get();
    }

    // ---------------- 自动补采 ----------------

    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void auto() {
        if (!leases.holds(Leases.BACKFILL)) {
            return;
        }
        BackfillProperties.Auto a = props.getAuto();
        if (!a.isEnabled()) {
            return;
        }
        try {
            var local = clock.instant().atZone(zone);
            LocalTime at = LocalTime.parse(a.getTime());
            if (local.toLocalTime().isBefore(at) || local.toLocalDate().equals(autoRanOn)) {
                return;
            }
            autoRanOn = local.toLocalDate();
            runAuto();
        } catch (RuntimeException e) {
            log.warn("自动补采失败：{}", e.toString());
        }
    }

    /** 按最近几天缺数的小时生成任务。 */
    List<Long> runAuto() {
        Instant now = clock.instant();
        var missing = validity.missingBetween(now.minus(Duration.ofDays(props.getAuto().getLookbackDays())), now);
        List<Long> ids = service.createAuto(missing);
        log.info("自动补采：{} 台数采仪有缺数，新建 {} 个任务", missing.size(), ids.size());
        return ids;
    }

    @Override
    public void close() {
        worker.shutdownNow();
    }
}
