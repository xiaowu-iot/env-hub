package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.model.AlarmInfo;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import io.github.xiaowuiot.env.platform.alarm.AlarmRecoveryListener;
import io.github.xiaowuiot.env.platform.common.AsyncBatchWriter;
import io.github.xiaowuiot.env.platform.org.OrgHierarchy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * 报警通知：订阅总线上的报警事件，按策略匹配（类型、级别、组织），过免打扰和限频两道闸门，
 * 再异步发到各渠道。
 * 报警恢复不走总线（恢复和确认在总线上都是 ALARM_UPDATED），由报警引擎直接回调 {@link #recovered}，策略里「恢复时通知」打开才发。
 * <p>
 * 外部渠道（钉钉、邮件……）慢或挂了不影响报警主流程：订阅者自己的队列满了丢弃最旧的；发送在虚拟线程里做，
 * 并发数有上限，排队数有上限（超了直接丢并计数）；每次请求有超时，失败按退避重试几次，最后结果记进发送记录。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class NotifyService implements SmartLifecycle, AlarmRecoveryListener {

    private static final int MAX_CONTENT = 4000;

    /** 编译后的策略。 */
    record CompiledPolicy(long id, String name, Set<String> types, int minLevel, Set<Long> orgs, List<Long> channelIds,
                          LocalTime quietStart, LocalTime quietEnd, int quietBypassLevel, Duration throttle,
                          String titleTemplate, String contentTemplate, boolean notifyClosed,
                          boolean notifyRecovered) {

        boolean matches(AlarmInfo a, MessageTemplate.Stage stage) {
            boolean wanted = switch (stage) {
                case RAISED -> true;
                case RECOVERED -> notifyRecovered;
                case CLOSED -> notifyClosed;
            };
            return wanted && a.level() >= minLevel
                    && (types.isEmpty() || types.contains(a.type()))
                    && a.device().orgId() != null && orgs.contains(a.device().orgId());
        }
    }

    record ChannelEntry(long id, String name, ChannelConfig config, boolean enabled) {
    }

    private record Snapshot(List<CompiledPolicy> policies, Map<Long, ChannelEntry> channels) {
    }

    /** 一次发送的结果（含重试）。 */
    public record SendOutcome(boolean success, int attempts, String error) {
    }

    private final EventBus bus;
    private final NotifyPolicyRepository policies;
    private final NotifyChannelRepository channels;
    private final NotifyRecordRepository records;
    private final ChannelDispatcher dispatcher;
    private final OrgHierarchy hierarchy;
    private final NotifyChannelCodec codec;
    private final PlatformProperties props;
    private final Clock clock;
    private final ZoneId zone;
    private final NotifyGate gate = new NotifyGate();
    private final AsyncBatchWriter<NotifyRecord> recordWriter;
    /** 发送用；停止时关掉，再启动时换一个新的 */
    private volatile ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore permits;
    private final AtomicInteger pending = new AtomicInteger();
    private volatile Snapshot snapshot = new Snapshot(List.of(), Map.of());
    private volatile EventBus.Subscription subscription;

    public NotifyService(EventBus bus, NotifyPolicyRepository policies, NotifyChannelRepository channels,
                         NotifyRecordRepository records, ChannelDispatcher dispatcher, OrgHierarchy hierarchy,
                         NotifyChannelCodec codec, PlatformProperties props, Clock clock, ZoneId zone,
                         TransactionTemplate tx) {
        this.bus = bus;
        this.policies = policies;
        this.channels = channels;
        this.records = records;
        this.dispatcher = dispatcher;
        this.hierarchy = hierarchy;
        this.codec = codec;
        this.props = props;
        this.clock = clock;
        this.zone = zone;
        this.permits = new Semaphore(props.getNotify().getMaxConcurrent());
        this.recordWriter = new AsyncBatchWriter<>("notify-record", 10_000, 200, Duration.ofMillis(500),
                batch -> tx.executeWithoutResult(s -> records.saveAll(batch)));
    }

    // ---------------- 报警事件 ----------------

    void onEvent(HubEvent event) {
        switch (event) {
            case HubEvent.AlarmRaised e -> dispatch(e.alarm(), MessageTemplate.Stage.RAISED);
            case HubEvent.AlarmClosed e -> dispatch(e.alarm(), MessageTemplate.Stage.CLOSED);
            default -> {
            }
        }
    }

    /** 报警引擎通知的恢复：按策略的「恢复时通知」发（不限频）。 */
    @Override
    public void recovered(AlarmInfo alarm) {
        dispatch(alarm, MessageTemplate.Stage.RECOVERED);
    }

    void dispatch(AlarmInfo alarm, MessageTemplate.Stage stage) {
        boolean raised = stage == MessageTemplate.Stage.RAISED;
        Snapshot s = snapshot;
        if (s.policies().isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        LocalTime local = LocalTime.ofInstant(now, zone);
        for (CompiledPolicy p : s.policies()) {
            if (!p.matches(alarm, stage)) {
                continue;
            }
            boolean bypass = p.quietBypassLevel() > 0 && alarm.level() >= p.quietBypassLevel();
            if (!bypass && NotifyGate.quiet(p.quietStart(), p.quietEnd(), local)) {
                continue;
            }
            // 限频只管「产生」：同一数采仪同类型反复报警时一个窗口内只通知一次
            if (raised && !gate.tryAcquire(p.id() + "|" + alarm.device().mn() + "|" + alarm.type(),
                    p.throttle(), now)) {
                continue;
            }
            String title = MessageTemplate.render(p.titleTemplate(), alarm, stage, zone);
            String content = MessageTemplate.render(p.contentTemplate(), alarm, stage, zone);
            NotifyMessage msg = new NotifyMessage(stage.event(), title, content, alarm);
            for (Long channelId : p.channelIds()) {
                ChannelEntry ch = s.channels().get(channelId);
                if (ch != null && ch.enabled()) {
                    submit(p.id(), ch, msg);
                }
            }
        }
    }

    private void submit(Long policyId, ChannelEntry ch, NotifyMessage msg) {
        if (pending.incrementAndGet() > props.getNotify().getQueueCapacity()) {
            pending.decrementAndGet();
            log.warn("通知排队已满，丢弃：渠道 {}，{}", ch.name(), msg.title());
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    permits.acquire();
                    try {
                        SendOutcome outcome = sendWithRetry(ch.config(), msg);
                        record(policyId, ch, msg, outcome);
                    } finally {
                        permits.release();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    pending.decrementAndGet();
                }
            });
        } catch (RejectedExecutionException e) {
            // 正在停止
            pending.decrementAndGet();
            log.warn("通知服务已停止，丢弃：渠道 {}，{}", ch.name(), msg.title());
        }
    }

    /** 同步发送并按退避重试（2 秒、4 秒……）；在虚拟线程里睡眠不占平台线程。 */
    public SendOutcome sendWithRetry(ChannelConfig config, NotifyMessage msg) {
        var cfg = props.getNotify();
        String error = null;
        int attempts = 0;
        for (int i = 0; i <= cfg.getMaxRetries(); i++) {
            attempts++;
            try {
                dispatcher.send(config, msg);
                return new SendOutcome(true, attempts, null);
            } catch (ChannelDispatcher.SendException e) {
                error = e.getMessage();
            } catch (RuntimeException e) {
                error = e.getClass().getSimpleName();
                log.debug("通知发送异常", e);
            }
            if (i < cfg.getMaxRetries()) {
                try {
                    Thread.sleep(cfg.getRetryBackoff().toMillis() << i);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return new SendOutcome(false, attempts, error);
    }

    void record(Long policyId, ChannelEntry ch, NotifyMessage msg, SendOutcome outcome) {
        NotifyRecord r = new NotifyRecord();
        r.setPolicyId(policyId);
        r.setChannelId(ch.id());
        r.setChannelType(ch.config().channelType());
        r.setChannelName(ch.name());
        AlarmInfo a = msg.alarm();
        if (a != null) {
            r.setAlarmId(a.alarmId());
            r.setSiteId(a.device().siteId());
            r.setOrgId(a.device().orgId());
            r.setSiteName(a.device().siteName());
            r.setMn(a.device().mn());
            r.setAlarmType(a.type());
        }
        r.setTitle(truncate(msg.title(), 255));
        r.setContent(truncate(msg.content(), MAX_CONTENT));
        r.setStatus(outcome.success() ? NotifyRecord.Status.SUCCESS : NotifyRecord.Status.FAILED);
        r.setAttempts(outcome.attempts());
        r.setError(truncate(outcome.error(), 255));
        r.setSentAt(clock.instant());
        recordWriter.offer(r);
        if (!outcome.success()) {
            log.warn("通知发送失败：渠道 {}，{}，{}", ch.name(), msg.title(), outcome.error());
        }
    }

    // ---------------- 配置加载 ----------------

    @TransactionalEventListener(fallbackExecution = true)
    public void onChanged(NotifyChanged e) {
        reload();
    }

    /** 集群下别的节点改了配置，最迟一分钟同步。 */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void reload() {
        try {
            Map<Long, ChannelEntry> chs = new HashMap<>();
            for (NotifyChannel c : channels.findAll()) {
                try {
                    chs.put(c.getId(), new ChannelEntry(c.getId(), c.getName(), codec.read(c), c.isEnabled()));
                } catch (RuntimeException ex) {
                    log.warn("通知渠道 {} 配置无法解析，已跳过", c.getName());
                }
            }
            List<CompiledPolicy> ps = policies.findByEnabledTrue().stream().map(this::compile).toList();
            snapshot = new Snapshot(ps, Map.copyOf(chs));
        } catch (RuntimeException e) {
            log.warn("加载通知配置失败，沿用旧配置：{}", e.toString());
        }
    }

    CompiledPolicy compile(NotifyPolicy p) {
        Set<String> types = p.getAlarmTypes() == null || p.getAlarmTypes().isBlank() ? Set.of()
                : Arrays.stream(p.getAlarmTypes().split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .map(s -> s.toUpperCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        Set<Long> roots = p.getOrgIds().isEmpty() ? Set.of(p.getOwnerOrgId()) : p.getOrgIds();
        Set<Long> orgs = new HashSet<>();
        roots.forEach(o -> orgs.addAll(hierarchy.subtree(o)));
        return new CompiledPolicy(p.getId(), p.getName(), types, p.getMinLevel(), Set.copyOf(orgs),
                List.copyOf(p.getChannelIds()), time(p.getQuietStart()), time(p.getQuietEnd()),
                p.getQuietBypassLevel(), Duration.ofMinutes(Math.max(0, p.getThrottleMinutes())),
                blankOr(p.getTitleTemplate(), MessageTemplate.defaultTitle()),
                blankOr(p.getContentTemplate(), MessageTemplate.defaultContent()), p.isNotifyClosed(),
                p.isNotifyRecovered());
    }

    private static LocalTime time(String s) {
        try {
            return s == null || s.isBlank() ? null : LocalTime.parse(s.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String blankOr(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s;
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    // ---------------- 生命周期 ----------------

    @Override
    public void start() {
        // 停止后又启动（应用上下文 stop / start）：换掉上次关掉的发送线程池、重新打开通知记录的写库队列
        if (executor.isShutdown()) {
            executor = Executors.newVirtualThreadPerTaskExecutor();
        }
        recordWriter.reopen();
        reload();
        subscription = bus.subscribe(new EventBus.Spec("platform-notify",
                Set.of(EventType.ALARM_RAISED, EventType.ALARM_CLOSED), 10_000, EventBus.Overflow.DROP_OLDEST, 1, 1),
                this::onEvent);
    }

    @Override
    public void stop() {
        EventBus.Subscription s = subscription;
        subscription = null;
        if (s != null) {
            s.close(Duration.ofSeconds(2));
        }
        ExecutorService pool = executor;
        pool.shutdown();
        try {
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        recordWriter.close();
    }

    @Override
    public boolean isRunning() {
        return subscription != null;
    }

    NotifyGate gate() {
        return gate;
    }
}
