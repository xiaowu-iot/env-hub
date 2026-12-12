package io.github.xiaowuiot.env.platform.lease;

import io.github.xiaowuiot.env.platform.common.DbTimes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * 平台节点之间的租约（{@code eh_lease}）：报警引擎、完整性补算、补采调度、数据保留清理、运维值守这类「全平台只该跑一份」的活，
 * 多个平台节点同时开着时只让持有租约的那个跑。
 * <pre>
 * if (!leases.holds(Leases.RETENTION)) {
 *     return;               // 别的节点在跑
 * }
 * </pre>
 * <ul>
 *   <li>第一次问某个租约时登记并当场去抢；之后后台线程每 {@code renew-interval} 续一次，到期时间往后推 {@code ttl}</li>
 *   <li>持有者失联（进程挂了、连不上库）不再续约，到期后别的节点在下一次续约时接管</li>
 *   <li>本节点判断自己还持有，看的是本地记下的到期时间减去一点余量，续约线程卡住时会先放手，不会和接管的节点重叠</li>
 *   <li>正常停机时释放自己的租约，别的节点马上能接；停止后又启动时，已登记的租约当场重新去抢（回调照常触发，不用重新登记）</li>
 *   <li>持有者标识默认是「主机名#节点号」，同一台机器重启后还是它，单节点重启不用等租约过期；
 *   各节点的时钟要同步（差得比余量还多时接管会提前）</li>
 * </ul>
 * 单节点部署时总是自己持有，行为和没有租约时一样；{@code eh.platform.lease.enabled=false} 时不查库，一律当持有。
 * <p>
 * 拿到、失去租约时可以挂回调（{@link #register}）：报警引擎拿到时从库里重新加载没关闭的报警，补采调度拿到时把上一任没跑完的任务重新排队。
 * 拿到时先跑回调再算持有，失去时先算不持有再跑回调。
 */
@Slf4j
public class Leases implements SmartLifecycle, AutoCloseable {

    /** 报警引擎（事件判断和定时检查） */
    public static final String ALARM = "alarm-engine";
    /** 数据完整性后台补算 */
    public static final String VALIDITY = "validity-recompute";
    /** 补采任务下发和自动补采 */
    public static final String BACKFILL = "backfill";
    /** 数据和流水的保留期清理 */
    public static final String RETENTION = "retention";
    /** 运维值守的定时巡检 */
    public static final String PATROL = "patrol";

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final String holder;
    private final Duration ttl;
    private final Duration renewInterval;
    private final Duration margin;
    private final boolean enabled;
    private final Map<String, State> states = new ConcurrentHashMap<>();
    private volatile ScheduledExecutorService renewer;
    private volatile boolean warned;

    /** 一个租约在本节点的状态。 */
    private static final class State {
        final String name;
        final List<Consumer<Boolean>> listeners = new CopyOnWriteArrayList<>();
        final ReentrantLock lock = new ReentrantLock();
        /** 本节点认为自己持有到什么时候（已扣掉余量），没持有为空 */
        volatile Instant heldUntil;
        /** 上一次通知回调时的状态 */
        boolean notified;

        State(String name) {
            this.name = name;
        }
    }

    /**
     * @param holder        本节点的标识
     * @param ttl           一次续约管多久
     * @param renewInterval 多久续一次，应明显小于 ttl
     * @param enabled       false 时不查库，一律当持有
     */
    public Leases(JdbcTemplate jdbc, Clock clock, String holder, Duration ttl, Duration renewInterval,
                  boolean enabled) {
        if (!renewInterval.isPositive() || renewInterval.compareTo(ttl) >= 0) {
            throw new IllegalArgumentException("续约间隔要大于 0 且小于租约时长");
        }
        this.jdbc = jdbc;
        this.clock = clock;
        this.holder = holder;
        this.ttl = ttl;
        this.renewInterval = renewInterval;
        // 余量：续约间隔和 1/6 租约时长取小，既给时钟误差留空间，又不至于续约前就先放手
        Duration sixth = ttl.dividedBy(6);
        this.margin = renewInterval.compareTo(sixth) < 0 ? renewInterval : sixth;
        this.enabled = enabled;
    }

    /** 不查库、一律当持有（单元测试，或者没有数据库时）。 */
    public static Leases alwaysHeld() {
        return new Leases(null, Clock.systemUTC(), "local", Duration.ofSeconds(30), Duration.ofSeconds(10), false);
    }

    public String holder() {
        return holder;
    }

    /**
     * 本节点现在是不是持有这个租约。第一次问时登记并当场去抢一次（会查库），之后只看内存，很便宜，可以每条事件都问。
     * 本来持有、按本地时间已经到期（续约线程卡了，或者时钟往前跳了）时当场续一次再回答。
     */
    public boolean holds(String name) {
        if (!enabled) {
            return true;
        }
        State s = states.get(name);
        if (s == null) {
            s = enroll(name, null);
        }
        Instant until = s.heldUntil;
        if (until == null) {
            return false;
        }
        if (clock.instant().isBefore(until)) {
            return true;
        }
        s.lock.lock();
        try {
            renew(s);
        } finally {
            s.lock.unlock();
        }
        until = s.heldUntil;
        return until != null && clock.instant().isBefore(until);
    }

    /** 持有时跑一下 task。 @return 跑了没有 */
    public boolean runIfHolder(String name, Runnable task) {
        if (!holds(name)) {
            return false;
        }
        task.run();
        return true;
    }

    /**
     * 登记一个租约并当场去抢一次；listener 在拿到（true）、失去（false）时回调，登记时已经拿到的也回调一次 true。
     * 回调在续约线程（或当前线程）上执行，出了异常只记日志。
     *
     * @param listener 可以为空
     */
    public void register(String name, Consumer<Boolean> listener) {
        enroll(name, listener);
    }

    private State enroll(String name, Consumer<Boolean> listener) {
        State s = states.computeIfAbsent(name, State::new);
        if (listener != null) {
            s.listeners.add(listener);
        }
        if (!enabled) {
            if (listener != null) {
                fire(s, listener, true);
            }
            return s;
        }
        s.lock.lock();
        try {
            if (listener != null && s.notified) {
                // 已经持有：新挂的回调补一次
                fire(s, listener, true);
            }
            renew(s);
        } finally {
            s.lock.unlock();
        }
        return s;
    }

    /** 立即续约一轮（后台线程定时调；测试里直接调）。 */
    public void renewNow() {
        for (State s : states.values()) {
            s.lock.lock();
            try {
                renew(s);
            } finally {
                s.lock.unlock();
            }
        }
    }

    /** 抢 / 续一次，按结果更新状态、触发回调。调用方持有 s.lock。 */
    private void renew(State s) {
        if (!enabled) {
            return;
        }
        Instant now = clock.instant();
        Boolean got = tryAcquire(s.name, now);
        if (got == null) {
            // 库连不上：不续也不放，等本地到期自然放手
            if (s.heldUntil != null && !now.isBefore(s.heldUntil)) {
                lost(s);
            }
            return;
        }
        if (got) {
            Instant until = now.plus(ttl).minus(margin);
            if (!s.notified) {
                s.notified = true;
                log.info("本节点（{}）拿到租约 {}", holder, s.name);
                for (Consumer<Boolean> l : s.listeners) {
                    fire(s, l, true);
                }
            }
            s.heldUntil = until;
        } else {
            lost(s);
        }
    }

    private void lost(State s) {
        s.heldUntil = null;
        if (s.notified) {
            s.notified = false;
            log.info("本节点（{}）不再持有租约 {}", holder, s.name);
            for (Consumer<Boolean> l : s.listeners) {
                fire(s, l, false);
            }
        }
    }

    /**
     * 库里抢一次：没人持有、已经过期、本来就是自己的，都改成自己并把到期时间往后推。
     *
     * @return 抢到了没有；库出错时为空
     */
    Boolean tryAcquire(String name, Instant now) {
        Object at = DbTimes.toDb(now);
        Object until = DbTimes.toDb(now.plus(ttl));
        try {
            int n = jdbc.update("update eh_lease set holder = ?, expires_at = ?, updated_at = ? "
                    + "where name = ? and (holder = ? or expires_at < ?)", holder, until, at, name, holder, at);
            if (n > 0) {
                warned = false;
                return true;
            }
            try {
                jdbc.update("insert into eh_lease (name, holder, expires_at, updated_at) values (?, ?, ?, ?)",
                        name, holder, until, at);
                warned = false;
                return true;
            } catch (DataIntegrityViolationException taken) {
                // 别的节点持有，还没过期
                return false;
            }
        } catch (DataAccessException e) {
            if (!warned) {
                warned = true;
                log.warn("租约 {} 续约失败（连不上库？），到期前保持现状：{}", name, e.toString());
            }
            return null;
        }
    }

    /** 释放本节点持有的全部租约（正常停机时），别的节点下一次续约就能接。 */
    public void releaseAll() {
        if (!enabled) {
            return;
        }
        try {
            jdbc.update("delete from eh_lease where holder = ?", holder);
        } catch (DataAccessException e) {
            log.debug("释放租约失败：{}", e.toString());
        }
        for (State s : states.values()) {
            s.lock.lock();
            try {
                lost(s);
            } finally {
                s.lock.unlock();
            }
        }
    }

    private static void fire(State s, Consumer<Boolean> l, boolean held) {
        try {
            l.accept(held);
        } catch (RuntimeException e) {
            log.warn("租约 {} 的回调出错：{}", s.name, e.toString());
        }
    }

    // ======================= 生命周期 =======================

    @Override
    public void start() {
        if (!enabled || renewer != null) {
            return;
        }
        // 停止（释放了全部租约）之后又启动：已登记的租约当场重新去抢，抢到了照常回调，
        // 不用等下一轮续约，使用方也不用重新登记
        try {
            renewNow();
        } catch (RuntimeException e) {
            log.warn("租约续约出错：{}", e.toString());
        }
        ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor(
                Thread.ofVirtual().name("eh-lease-renew").factory());
        long every = renewInterval.toMillis();
        s.scheduleWithFixedDelay(() -> {
            try {
                renewNow();
            } catch (RuntimeException e) {
                log.warn("租约续约出错：{}", e.toString());
            }
        }, every, every, TimeUnit.MILLISECONDS);
        renewer = s;
    }

    @Override
    public void stop() {
        ScheduledExecutorService s = renewer;
        renewer = null;
        if (s != null) {
            s.shutdownNow();
        }
        releaseAll();
    }

    @Override
    public boolean isRunning() {
        return renewer != null;
    }

    /** 比用租约的组件（报警引擎等，默认阶段）早启动、晚停：它们停下之后才放手。 */
    @Override
    public int getPhase() {
        return 0;
    }

    @Override
    public void close() {
        stop();
    }
}
