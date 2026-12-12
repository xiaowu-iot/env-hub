package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.core.ops.LinkStatusProvider;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.integration.push.deliver.DelivererFactory;
import io.github.xiaowuiot.env.integration.push.outbox.JdbcOutboxStore;
import io.github.xiaowuiot.env.integration.push.outbox.OutboxStore;
import io.github.xiaowuiot.env.integration.push.outbox.OutboxWriter;
import io.github.xiaowuiot.env.integration.support.Backoff;
import io.github.xiaowuiot.env.integration.support.CircuitBreaker;
import io.github.xiaowuiot.env.integration.support.ConfigChanged;
import io.github.xiaowuiot.env.integration.support.RecentErrors;
import io.github.xiaowuiot.env.integration.support.ScopeGuard;
import io.github.xiaowuiot.env.platform.org.OrgHierarchy;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiPredicate;

/**
 * 推送中心的运行时：订阅事件总线，按订阅索引匹配（类型 → 站点范围 → 周期 → 因子 → 过滤条件）、渲染，
 * 交给各目标的投递通道。
 * <p>
 * 热更新：后台改了目标或订阅，事务提交后 {@link #reload()} 重新编译订阅索引（整体替换，读路径无锁）；
 * 目标配置有变化的通道重建，旧通道里没送完的消息经 outbox 交接给新通道，不丢。
 * <p>
 * 原始报文（raw）只有被订阅时才向总线订阅：接入层只在有订阅者时才为每帧构造原始报文事件。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.INTEGRATION)
@ConditionalOnProperty(prefix = "eh.integration.push", name = "enabled", matchIfMissing = true)
public class PushDispatcher implements SmartLifecycle, LinkStatusProvider {

    private final EventBus bus;
    private final PushTargetRepository targets;
    private final PushSubscriptionRepository subscriptions;
    private final PushTargetCodec codec;
    private final DelivererFactory deliverers;
    private final IntegrationProperties.Push props;
    private final Clock clock;
    private final OutboxStore outbox;
    private final PushStatStore statStore;
    private final OutboxWriter writer;
    private final TargetChannel.Context channelContext;
    /** 组织包含关系（含下级）；只开互联角色、没有平台模块时只认直接所属的组织 */
    private final BiPredicate<Long, Long> orgContains;

    private final ReentrantLock reloadLock = new ReentrantLock();
    private final Map<Long, TargetChannel> channels = new ConcurrentHashMap<>();
    private volatile SubscriptionIndex index = SubscriptionIndex.EMPTY;
    private volatile EventBus.Subscription subscription;
    private volatile EventBus.Subscription rawSubscription;
    private volatile boolean running;

    private final ObjectProvider<ScopeGuard> scopeGuard;

    public PushDispatcher(EventBus bus, PushTargetRepository targets, PushSubscriptionRepository subscriptions,
                          PushTargetCodec codec, DelivererFactory deliverers, IntegrationProperties props, Clock clock,
                          JdbcTemplate jdbc, ObjectProvider<MeterRegistry> meters,
                          ObjectProvider<OrgHierarchy> hierarchy, ObjectProvider<ScopeGuard> scopeGuard) {
        this.scopeGuard = scopeGuard;
        this.bus = bus;
        this.targets = targets;
        this.subscriptions = subscriptions;
        this.codec = codec;
        this.deliverers = deliverers;
        this.props = props.getPush();
        this.clock = clock;
        this.outbox = new JdbcOutboxStore(jdbc, clock);
        this.statStore = new PushStatStore(jdbc);
        this.writer = new OutboxWriter(outbox, this.props.getOutboxWriterCapacity());
        this.writer.onWritten(() -> channels.values().forEach(TargetChannel::hintOutbox));
        this.channelContext = new TargetChannel.Context(this.props, outbox, writer,
                Backoff.exponential(this.props.getBackoffInitial(), this.props.getBackoffMax()), clock,
                meters.getIfAvailable(SimpleMeterRegistry::new));
        OrgHierarchy h = hierarchy.getIfAvailable();
        this.orgContains = h == null ? Objects::equals : (ancestor, org) -> h.contains(ancestor, org);
    }

    // ======================= 生命周期 =======================

    @Override
    public void start() {
        // 停了再启（比如容器暂停后恢复）时 outbox 写入线程已经关了，先重新打开
        writer.reopen();
        reload();
        EnumSet<EventType> types = EnumSet.allOf(EventType.class);
        types.remove(EventType.RAW_FRAME);
        subscription = bus.subscribeBatch(new EventBus.Spec("push", types, props.getBusCapacity(),
                EventBus.Overflow.DROP_NEWEST, Math.max(1, props.getBusPartitions()), 256), this::onEvents);
        running = true;
        syncRawSubscription();
        log.info("推送中心已启动：目标 {} 个，订阅 {} 条", channels.size(), index.size());
    }

    @Override
    public void stop() {
        running = false;
        if (subscription != null) {
            subscription.close(Duration.ofSeconds(5));
        }
        closeRaw();
        // 先停通道（内存里的转存 outbox），最后把 outbox 写队列刷盘
        channels.values().forEach(TargetChannel::close);
        channels.clear();
        writer.close();
        log.info("推送中心已停止");
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** 晚于数据库、事件总线启动，早于它们停止。 */
    @Override
    public int getPhase() {
        return DEFAULT_PHASE - 100;
    }

    // ======================= 事件处理 =======================

    void onEvents(List<HubEvent> events) {
        SubscriptionIndex idx = index;
        if (idx.size() == 0) {
            return;
        }
        for (HubEvent e : events) {
            dispatch(idx, e, null, false);
        }
    }

    /**
     * 一条事件按订阅分发。
     *
     * @param only   只给这个订阅（按时段补推时），空表示全部命中的订阅
     * @param replay 是不是补推（报文里带 replay 标记）
     * @return 进了投递通道的条数
     */
    int dispatch(SubscriptionIndex idx, HubEvent e, Long only, boolean replay) {
        SubscriptionIndex.Compiled[] subs = idx.forType(e.type());
        if (subs.length == 0) {
            return 0;
        }
        Map<String, Object> standard = null;
        int n = 0;
        for (SubscriptionIndex.Compiled s : subs) {
            if (only != null && s.id() != only) {
                continue;
            }
            TargetChannel channel = channels.get(s.targetId());
            if (channel == null || !s.scope().matches(e.device(), orgContains) || !s.acceptsPeriod(e)) {
                continue;
            }
            try {
                if (standard == null) {
                    // 渲染一次，所有订阅共用；只有真的有订阅命中时才渲染
                    standard = StandardMessages.render(e, replay);
                }
                Map<String, Object> message = StandardMessages.onlyFactors(standard, s.factors());
                if (message == null || !s.filter().test(message)) {
                    continue;
                }
                long id = Ids.next();
                String payload = codec.json().writeValueAsString(s.template().apply(StandardMessages.withId(message, id)));
                channel.offer(new PushMessage(id, s.targetId(), s.id(), e.type().code(), e.device().mn(),
                        e.device().siteId(), e.occurredAt(), payload, 0));
                n++;
            } catch (RuntimeException ex) {
                // 单条订阅渲染失败（比如事件里有无法序列化的扩展字段）不影响其他订阅
                log.warn("推送订阅 {} 处理事件 {} 失败：{}", s.name(), e.type().code(), ex.toString());
            }
        }
        return n;
    }

    /** 按时段补推：把一条从库里重建的事件只交给指定订阅。 */
    public int replay(long subscriptionId, HubEvent event) {
        return dispatch(index, event, subscriptionId, true);
    }

    /** 订阅当前是否生效（启用、目标启用且配置有效）。 */
    public boolean active(long subscriptionId) {
        for (EventType t : EventType.values()) {
            for (SubscriptionIndex.Compiled c : index.forType(t)) {
                if (c.id() == subscriptionId) {
                    return channels.containsKey(c.targetId());
                }
            }
        }
        return false;
    }

    // ======================= 热更新 =======================

    @TransactionalEventListener(fallbackExecution = true)
    public void onConfigChanged(ConfigChanged event) {
        if (event.area() == ConfigChanged.Area.PUSH) {
            reload();
        }
    }

    /** 从库里重新加载目标和订阅。 */
    public void reload() {
        reloadLock.lock();
        try {
            Map<Long, PushTarget> enabled = new HashMap<>();
            targets.findByEnabledTrue().forEach(t -> enabled.put(t.getId(), t));
            // 删掉或停用的目标：关掉通道（剩余消息转存 outbox，重新启用后接着送）
            for (Long id : List.copyOf(channels.keySet())) {
                if (!enabled.containsKey(id)) {
                    channels.remove(id).close();
                }
            }
            for (PushTarget t : enabled.values()) {
                TargetChannel existing = channels.get(t.getId());
                if (existing != null && existing.settings().configVersion() == t.getVersion()) {
                    continue;
                }
                try {
                    TargetChannel created = new TargetChannel(new TargetChannel.Settings(t.getId(), t.getName(),
                            t.getType(), t.getRateLimit(), t.getMaxAttempts(), t.getVersion()),
                            deliverers.create(codec.read(t), "env-hub-push-" + t.getId()), channelContext);
                    TargetChannel old = channels.put(t.getId(), created);
                    if (old != null) {
                        old.close();
                        created.hintOutbox();
                    }
                } catch (RuntimeException e) {
                    log.error("推送目标 {} 配置无法加载，已跳过", t.getName(), e);
                }
            }
            List<SubscriptionIndex.Compiled> compiled = new ArrayList<>();
            for (PushSubscription s : subscriptions.findByEnabledTrue()) {
                if (!enabled.containsKey(s.getTargetId())) {
                    continue;
                }
                try {
                    compiled.add(codec.compile(s));
                } catch (RuntimeException e) {
                    log.error("推送订阅 {} 编译失败，已跳过", s.getName(), e);
                }
            }
            index = new SubscriptionIndex(compiled);
            if (running) {
                syncRawSubscription();
            }
            log.debug("推送配置已重新加载：目标 {} 个，订阅 {} 条", channels.size(), compiled.size());
        } finally {
            reloadLock.unlock();
        }
    }

    /** 有订阅原始报文时才向总线订阅它，没有了就退订。 */
    private void syncRawSubscription() {
        boolean wanted = index.wantsRaw();
        if (wanted && rawSubscription == null) {
            rawSubscription = bus.subscribeBatch(new EventBus.Spec("push-raw", java.util.Set.of(EventType.RAW_FRAME),
                    props.getBusCapacity(), EventBus.Overflow.DROP_NEWEST, 1, 256), this::onEvents);
        } else if (!wanted) {
            closeRaw();
        }
    }

    private void closeRaw() {
        EventBus.Subscription s = rawSubscription;
        rawSubscription = null;
        if (s != null) {
            s.close(Duration.ofSeconds(1));
        }
    }

    /** 死信重投后叫醒对应目标去 outbox 取。 */
    public void hintOutbox(Long targetId) {
        if (targetId == null) {
            channels.values().forEach(TargetChannel::hintOutbox);
        } else {
            Optional.ofNullable(channels.get(targetId)).ifPresent(TargetChannel::hintOutbox);
        }
    }

    // ======================= 统计、链路状态 =======================

    /**
     * 一个目标当前的运行状态。
     *
     * @param running       通道是否在运行（目标启用且配置有效）
     * @param queued        内存队列积压
     * @param outboxPending outbox 待重发
     * @param deadLetters   死信数
     */
    public record Runtime(long targetId, boolean running, int queued, long outboxPending, long deadLetters,
                          CircuitBreaker.State breaker, int consecutiveFailures, Instant breakerOpenUntil,
                          long success, long failure, long dead, long spilled, double avgLatencyMs, String lastError,
                          Instant lastErrorAt) {
    }

    public Runtime runtime(long targetId) {
        TargetChannel c = channels.get(targetId);
        long pending = outbox.countPending(targetId);
        long deadLetters = outbox.countDead(targetId);
        if (c == null) {
            return new Runtime(targetId, false, 0, pending, deadLetters, null, 0, null, 0, 0, 0, 0, 0, null, null);
        }
        var b = c.breaker();
        var s = c.stats();
        return new Runtime(targetId, true, c.queued(), pending, deadLetters, b.state(), b.consecutiveFailures(),
                b.openUntil(), s.success(), s.failure(), s.dead(), s.spilled(), s.averageLatencyMs(), c.lastError(),
                c.lastErrorAt());
    }

    public List<RecentErrors.Entry> recentFailures(long targetId) {
        TargetChannel c = channels.get(targetId);
        return c == null ? List.of() : c.failures().list();
    }

    /** 平台监控页的推送链路：熔断为 DOWN，有积压或最近失败为 DEGRADED。只读内存。 */
    @Override
    public List<LinkStatus> links() {
        List<LinkStatus> out = new ArrayList<>();
        for (TargetChannel c : channels.values()) {
            var b = c.breaker();
            LinkStatus.State state;
            String detail = null;
            if (b.state() == CircuitBreaker.State.OPEN) {
                state = LinkStatus.State.DOWN;
                detail = c.lastError();
            } else if (c.queued() > 0 || b.consecutiveFailures() > 0) {
                state = LinkStatus.State.DEGRADED;
                detail = c.lastError() != null ? c.lastError()
                        : Messages.get("push.link.backlog", c.queued());
            } else {
                state = LinkStatus.State.UP;
            }
            out.add(new LinkStatus("push", String.valueOf(c.settings().targetId()), c.settings().name(), state, detail,
                    c.lastErrorAt()));
        }
        return ScopeGuard.forCaller(out, scopeGuard);
    }

    public OutboxStore outbox() {
        return outbox;
    }

    public PushStatStore statStore() {
        return statStore;
    }

    /** 每分钟把各目标的增量落库。 */
    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    public void flushStats() {
        Instant now = clock.instant();
        Instant minute = now.truncatedTo(ChronoUnit.MINUTES).minus(1, ChronoUnit.MINUTES);
        for (TargetChannel c : channels.values()) {
            TargetStats.Delta d = c.stats().drainDelta();
            if (d.empty()) {
                continue;
            }
            try {
                statStore.add(c.settings().targetId(), minute, d, now);
            } catch (RuntimeException e) {
                log.warn("推送统计落库失败：{}", e.toString());
            }
        }
    }

    /** 清理过期的分钟统计。定时清理统一由平台的保留期任务按表名做，这里留给手动调用。 */
    public void purgeStats() {
        int n = statStore.purgeBefore(clock.instant().minus(Duration.ofDays(Math.max(1,
                props.getStatsRetentionDays()))));
        if (n > 0) {
            log.info("已清理 {} 条过期推送统计", n);
        }
    }
}
