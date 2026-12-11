package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.core.ops.LinkStatusProvider;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.DataType;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.Mode;
import io.github.xiaowuiot.env.integration.support.Backoff;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;
import io.github.xiaowuiot.env.integration.support.ScopeGuard;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * HJ 212 转发的运行时：按上级平台建连接和发送通道，订阅总线把数据放进转发队列，定时维护队列，汇总链路状态。
 * <ul>
 *   <li>重组：订阅实时、统计、其他数据和现场机信息事件，按绑定组包进队</li>
 *   <li>原样透传：订阅接入层的原始报文事件（只在有原样透传的上级平台时订阅，接入层没有订阅者时不产生这类事件）</li>
 *   <li>进队时链路不通的记为补发；每台数采仪按数据时间先后发</li>
 *   <li>维护：积压超上限丢最旧的并计数，清理过期的已发送记录和死信，刷新计数</li>
 * </ul>
 * 链路状态实现 {@link LinkStatusProvider}（分类 {@code forward}），平台监控和「转发链路中断」报警读它。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.INTEGRATION)
public class ForwardService implements SmartLifecycle, LinkStatusProvider, ForwardContext.KeyStore {

    static final String CATEGORY = "forward";
    private static final TypeReference<LinkedHashMap<String, String>> MAP = new TypeReference<>() {
    };

    private final IntegrationProperties.Forward props;
    private final ForwardTargetRepository targets;
    private final ForwardBindingRepository bindings;
    private final OutboxStore store;
    private final HistoryReader history;
    private final ForwardDevices devices;
    private final SecretFields secrets;
    private final EventBus bus;
    private final OutboundGuard guard;
    private final Clock clock;
    private final ZoneId protocolZone;
    private final ZoneId hubZone;
    private final JsonMapper json;
    private final QnGenerator qn;

    private final Map<Long, TargetRuntime> runtimes = new ConcurrentHashMap<>();
    private volatile Map<Long, List<ForwardLane>> routes = Map.of();
    private volatile Map<Long, OutboxStore.Counts> counts = Map.of();
    private volatile EventLoopGroup group;
    private volatile ForwardContext ctx;
    private volatile EventBus.Subscription dataSubscription;
    private volatile EventBus.Subscription rawSubscription;
    private volatile ScheduledExecutorService maintenance;
    private volatile boolean running;

    private final ObjectProvider<ScopeGuard> scopeGuard;

    public ForwardService(IntegrationProperties props, ForwardTargetRepository targets,
                          ForwardBindingRepository bindings, OutboxStore store, HistoryReader history,
                          ForwardDevices devices, SecretFields secrets, EventBus bus, OutboundGuard guard, Clock clock,
                          ProtocolZone protocolZone, ZoneId hubZone, JsonMapper json,
                          ObjectProvider<ScopeGuard> scopeGuard) {
        this.scopeGuard = scopeGuard;
        this.props = props.getForward();
        this.targets = targets;
        this.bindings = bindings;
        this.store = store;
        this.history = history;
        this.devices = devices;
        this.secrets = secrets;
        this.bus = bus;
        this.guard = guard;
        this.clock = clock;
        this.protocolZone = protocolZone.zone();
        this.hubZone = hubZone;
        this.json = json;
        this.qn = new QnGenerator(clock, this.protocolZone);
    }

    // ======================= 生命周期 =======================

    @Override
    public void start() {
        if (!props.isEnabled()) {
            log.info("HJ 212 转发已关闭（eh.integration.forward.enabled=false）");
            running = true;
            return;
        }
        EventLoopGroup g = new MultiThreadIoEventLoopGroup(Math.min(4, Runtime.getRuntime().availableProcessors()),
                NioIoHandler.newFactory());
        group = g;
        ctx = new ForwardContext(props, store, history, devices, guard, g, clock, protocolZone, qn,
                Backoff.exponential(props.getReconnectInitial(), props.getReconnectMax()),
                Backoff.exponential(props.getRetryInitial(), props.getRetryMax()), this);
        try {
            for (ForwardTarget t : targets.findAllByOrderByIdAsc()) {
                startRuntime(t);
            }
        } catch (RuntimeException e) {
            log.warn("加载 HJ 212 转发配置失败：{}", e.toString());
        }
        rebuildRoutes();
        dataSubscription = bus.subscribeBatch(new EventBus.Spec("forward", EnumSet.of(EventType.DATA_RTD,
                EventType.DATA_STAT, EventType.DATA_OTHER, EventType.SITE_INFO), props.getBusCapacity(),
                EventBus.Overflow.DROP_NEWEST, props.getBusPartitions(), 200), this::onEvents);
        updateRawSubscription();
        ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "eh-forward-maintenance");
            t.setDaemon(true);
            return t;
        });
        long every = Math.max(1, props.getMaintenanceInterval().toMillis());
        s.scheduleWithFixedDelay(this::maintain, 0, every, TimeUnit.MILLISECONDS);
        maintenance = s;
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        ScheduledExecutorService s = maintenance;
        if (s != null) {
            s.shutdownNow();
        }
        closeQuietly(dataSubscription);
        closeQuietly(rawSubscription);
        rawSubscription = null;
        runtimes.values().forEach(TargetRuntime::stop);
        runtimes.clear();
        EventLoopGroup g = group;
        if (g != null) {
            g.shutdownGracefully(0, 2, TimeUnit.SECONDS);
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        // 晚于事件总线、数据源启动，早于它们停止
        return Integer.MAX_VALUE - 200;
    }

    private static void closeQuietly(EventBus.Subscription s) {
        if (s != null) {
            try {
                s.close();
            } catch (RuntimeException e) {
                log.debug("取消订阅失败", e);
            }
        }
    }

    // ======================= 配置变更 =======================

    /** 上级平台或它的绑定改了：整个重建（队列在库里，不丢）。 */
    public synchronized void reload(long targetId) {
        if (ctx == null) {
            return;
        }
        TargetRuntime old = runtimes.remove(targetId);
        if (old != null) {
            old.stop();
        }
        targets.findById(targetId).ifPresent(this::startRuntime);
        rebuildRoutes();
        updateRawSubscription();
    }

    private void startRuntime(ForwardTarget t) {
        TargetRuntime rt = new TargetRuntime(t, ctx);
        if (t.isEnabled()) {
            List<ForwardBinding> list = bindings.findByTargetId(t.getId()).stream().filter(ForwardBinding::isEnabled)
                    .toList();
            Map<Long, ForwardDevices.Dau> daus = devices.find(list.stream().map(ForwardBinding::getDauId).toList());
            for (ForwardBinding b : list) {
                ForwardDevices.Dau dau = daus.get(b.getDauId());
                if (dau == null) {
                    continue;
                }
                try {
                    rt.add(lane(rt, t, b, dau));
                } catch (RuntimeException e) {
                    log.warn("HJ 212 转发 {}：绑定 {} 加载失败：{}", t.getName(), b.getId(), e.toString());
                }
            }
            rt.start();
        }
        runtimes.put(t.getId(), rt);
    }

    private ForwardLane lane(TargetRuntime rt, ForwardTarget t, ForwardBinding b, ForwardDevices.Dau dau) {
        Set<DataType> types = DataType.parse(t.getDataTypes());
        Set<DataType> own = DataType.parse(b.getDataTypes());
        if (!own.isEmpty()) {
            types.retainAll(own);
        }
        if (t.modeEnum() == Mode.RAW) {
            return new ForwardLane(rt, ctx, b, dau, types, null, null, null, null);
        }
        int version = VersionBridge.code(t.getTargetVersion());
        String st = b.getUpstreamSt() != null && !b.getUpstreamSt().isBlank() ? b.getUpstreamSt() : dau.st();
        FrameComposer.Rules rules = new FrameComposer.Rules(version, t.isWaitAck(), b.getUpstreamMn(), st,
                csv(b.getFactorFilter()), codeMap(b.getCodeMap()));
        String password = secrets.open(SecretField.FORWARD_PASSWORD, b.getId(), b.getUpstreamPwEnc());
        String key = secrets.open(SecretField.FORWARD_KEY, b.getId(), b.getUpstreamKeyEnc());
        byte[] previous = null;
        if (b.getUpstreamPrevKeyEnc() != null && b.getPrevKeyUntil() != null
                && b.getPrevKeyUntil().isAfter(clock.instant())) {
            previous = ascii(secrets.open(SecretField.FORWARD_PREVIOUS_KEY, b.getId(), b.getUpstreamPrevKeyEnc()));
        }
        FrameComposer.Identity id = new FrameComposer.Identity(b.getUpstreamMn(), password, st, version, ascii(key));
        return new ForwardLane(rt, ctx, b, dau, types, rules, id, previous, b.getPrevKeyUntil());
    }

    private void rebuildRoutes() {
        Map<Long, List<ForwardLane>> r = new HashMap<>();
        for (TargetRuntime rt : runtimes.values()) {
            for (ForwardLane l : rt.lanes()) {
                r.computeIfAbsent(l.dauId(), k -> new ArrayList<>()).add(l);
            }
        }
        routes = r;
    }

    /** 有原样透传的上级平台时才订阅原始报文：接入层只在有订阅者时才生成这类事件。 */
    private void updateRawSubscription() {
        boolean need = runtimes.values().stream().anyMatch(rt -> rt.mode() == Mode.RAW && !rt.lanes().isEmpty());
        if (need && rawSubscription == null) {
            rawSubscription = bus.subscribeBatch(new EventBus.Spec("forward-raw", Set.of(EventType.RAW_FRAME),
                    props.getBusCapacity(), EventBus.Overflow.DROP_NEWEST, props.getBusPartitions(), 200),
                    this::onEvents);
        } else if (!need && rawSubscription != null) {
            closeQuietly(rawSubscription);
            rawSubscription = null;
        }
    }

    // ======================= 进队 =======================

    void onEvents(List<HubEvent> events) {
        Map<Long, List<ForwardLane>> r = routes;
        if (r.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        List<OutboxStore.Row> rows = new ArrayList<>();
        Set<ForwardLane> touched = new LinkedHashSet<>();
        for (HubEvent e : events) {
            Long dauId = e.device() == null ? null : e.device().dauId();
            List<ForwardLane> lanes = dauId == null ? null : r.get(dauId);
            if (lanes == null) {
                continue;
            }
            for (ForwardLane lane : lanes) {
                for (FrameComposer.Draft d : drafts(e, lane)) {
                    if (!lane.accepts(d.type())) {
                        continue;
                    }
                    TargetRuntime rt = lane.runtime();
                    rows.add(OutboxStore.Row.pending(rt.target().getId(), lane.bindingId(), lane.dauId(),
                            lane.dau().mn(), lane.mn(), d.cn(), d.type(), d.dataTime(), d.segment(),
                            d.deviceEncrypted(), d.refill() || !rt.connected(lane), now));
                    touched.add(lane);
                }
            }
        }
        if (rows.isEmpty()) {
            return;
        }
        store.insert(rows);
        touched.forEach(ForwardLane::wake);
    }

    private List<FrameComposer.Draft> drafts(HubEvent e, ForwardLane lane) {
        Mode mode = lane.mode();
        if (e instanceof HubEvent.RawFrame raw) {
            if (mode != Mode.RAW) {
                return List.of();
            }
            FrameComposer.Draft d = FrameComposer.raw(raw, protocolZone);
            return d == null ? List.of() : List.of(d);
        }
        if (mode != Mode.REBUILD) {
            return List.of();
        }
        try {
            return FrameComposer.rebuild(e, lane.rules(), lane.dau().st(), protocolZone, qn);
        } catch (RuntimeException ex) {
            log.debug("HJ 212 转发：组包失败 {}", ex.toString());
            return List.of();
        }
    }

    /**
     * 按时间段从本地库补发（只有重组能补发：原样透传要设备的原始报文，库里没有）。
     *
     * @return 进队的条数
     */
    public int replay(ForwardTarget t, List<ForwardBinding> list, Set<DataType> types, Instant begin, Instant end) {
        TargetRuntime rt = runtimes.get(t.getId());
        Map<Long, ForwardDevices.Dau> daus = devices.find(list.stream().map(ForwardBinding::getDauId).toList());
        Instant now = clock.instant();
        List<OutboxStore.Row> rows = new ArrayList<>();
        int max = props.getReplayMaxRows();
        for (ForwardBinding b : list) {
            ForwardDevices.Dau dau = daus.get(b.getDauId());
            if (dau == null) {
                continue;
            }
            ForwardLane lane = rt == null ? null : rt.lane(b.getId());
            FrameComposer.Rules rules = lane != null ? lane.rules() : lane(rt == null ? new TargetRuntime(t, ctx) : rt,
                    t, b, dau).rules();
            for (DataType type : types) {
                for (HistoryReader.Record rec : history.read(dau.id(), type, begin, end, max + 1)) {
                    FrameComposer.Draft d = FrameComposer.rebuild(rec.cn(), rec.dataTime(), rec.values(),
                            dau.version(), dau.st(), true, rules, protocolZone, qn);
                    if (d == null) {
                        continue;
                    }
                    rows.add(OutboxStore.Row.pending(t.getId(), b.getId(), dau.id(), dau.mn(), b.getUpstreamMn(),
                            d.cn(), d.type(), d.dataTime(), d.segment(), false, true, now));
                    if (rows.size() > max) {
                        throw new BizException(IntegrationError.FORWARD_REPLAY_TOO_MANY,
                                Messages.get("forward.replay.tooMany", max));
                    }
                }
            }
        }
        rows.sort((a, b) -> a.dataTime().compareTo(b.dataTime()));
        for (int i = 0; i < rows.size(); i += 500) {
            store.insert(rows.subList(i, Math.min(rows.size(), i + 500)));
        }
        if (rt != null) {
            list.forEach(b -> rt.wake(b.getId()));
        }
        return rows.size();
    }

    /** 手动重发一条后叫醒对应的发送通道。 */
    public void wake(long targetId, long bindingId) {
        TargetRuntime rt = runtimes.get(targetId);
        if (rt != null) {
            rt.wake(bindingId);
        }
    }

    // ======================= 维护 =======================

    void maintain() {
        try {
            Instant now = clock.instant();
            for (TargetRuntime rt : runtimes.values()) {
                ForwardTarget t = rt.target();
                int dropped = store.trimBacklog(t.getId(), Math.max(1, t.getBacklogLimit()));
                if (dropped > 0) {
                    store.addDropped(t.getId(), dropped);
                    log.warn("HJ 212 转发 {}：积压超过 {} 条，丢弃最旧的 {} 条", t.getName(), t.getBacklogLimit(), dropped);
                }
            }
            store.purge(now.minus(props.getSentRetention()), now.minus(props.getDeadRetention()));
            refreshCounts();
        } catch (RuntimeException e) {
            log.warn("HJ 212 转发队列维护失败：{}", e.toString());
        }
    }

    void refreshCounts() {
        counts = store.counts(LocalDate.now(clock.withZone(hubZone)).atStartOfDay(hubZone).toInstant());
    }

    // ======================= 上级换钥 =======================

    @Override
    public boolean saveUpstreamKey(long bindingId, String newKey, String skCreateTime) {
        try {
            Optional<ForwardBinding> found = bindings.findById(bindingId);
            if (found.isEmpty()) {
                return false;
            }
            ForwardBinding b = found.get();
            String current = secrets.open(SecretField.FORWARD_KEY, b.getId(), b.getUpstreamKeyEnc());
            b.setUpstreamPrevKeyEnc(current == null ? null
                    : secrets.seal(SecretField.FORWARD_PREVIOUS_KEY, b.getId(), current));
            b.setPrevKeyUntil(current == null ? null : clock.instant().plus(props.getPreviousKeyGrace()));
            b.setUpstreamKeyEnc(secrets.seal(SecretField.FORWARD_KEY, b.getId(), newKey));
            b.setUpstreamKeyFp(MasterKeyCipher.fingerprint(newKey));
            b.setUpstreamKeyCreated(skCreateTime);
            bindings.save(b);
            return true;
        } catch (RuntimeException e) {
            log.warn("保存上级下发的新密钥失败（绑定 {}）：{}", bindingId, e.toString());
            return false;
        }
    }

    // ======================= 状态 =======================

    /** 一个上级平台当前的状态和计数。 */
    public record State(ForwardTypes.TargetStatus status, LinkStatus.State linkState, int linksUp, int linksTotal,
                        Instant since, Instant lastConnectedAt, String lastError, long backlog, long sentToday,
                        long failedToday, Instant lastSuccessAt) {
    }

    public State state(ForwardTarget t) {
        TargetRuntime rt = runtimes.get(t.getId());
        OutboxStore.Counts c = counts.getOrDefault(t.getId(), OutboxStore.Counts.ZERO);
        Instant last = c.lastSuccessAt();
        if (rt != null && rt.lastSuccessAt() != null && (last == null || rt.lastSuccessAt().isAfter(last))) {
            last = rt.lastSuccessAt();
        }
        if (rt == null || !t.isEnabled()) {
            return new State(t.isEnabled() ? ForwardTypes.TargetStatus.CONNECTING : ForwardTypes.TargetStatus.DISABLED,
                    LinkStatus.State.STOPPED, 0, 0, t.getUpdatedAt(), null, null, c.backlog(), c.sentToday(),
                    c.failedToday(), last);
        }
        TargetRuntime.Health h = rt.health();
        return new State(h.status(), h.linkState(), h.up(), h.total(), h.since(), h.lastConnectedAt(), h.lastError(),
                c.backlog(), c.sentToday(), c.failedToday(), last);
    }

    @Override
    public List<LinkStatus> links() {
        List<LinkStatus> out = new ArrayList<>();
        for (TargetRuntime rt : runtimes.values()) {
            ForwardTarget t = rt.target();
            State s = state(t);
            String detail = s.linksTotal() > 0
                    ? Messages.get("forward.link.detail", s.linksUp(), s.linksTotal(), s.backlog())
                    : s.lastError();
            if (s.linkState() == LinkStatus.State.DOWN && s.lastError() != null) {
                detail = detail + "；" + s.lastError();
            }
            out.add(new LinkStatus(CATEGORY, String.valueOf(t.getId()), t.getName(), s.linkState(), detail, s.since()));
        }
        return ScopeGuard.forCaller(out, scopeGuard);
    }

    /** 连通测试：另建一条连接，2025 有绑定时发 9015 等 9013。 */
    public LinkTester.Result test(ForwardTarget t) {
        EventLoopGroup g = group;
        if (g == null) {
            return new LinkTester.Result(false, 0, Messages.get("forward.test.disabled"));
        }
        UpstreamLink.Heartbeat hb = null;
        TargetRuntime rt = runtimes.get(t.getId());
        if (rt != null) {
            for (ForwardLane l : rt.lanes()) {
                FrameComposer.Identity id = l.loadIdentity();
                if (id != null && l.mn() != null) {
                    hb = new UpstreamLink.Heartbeat(l.mn(), id.password(), id.st(), id.version());
                    break;
                }
            }
        }
        return LinkTester.test(t.getHost(), t.getPort(), hb, guard, g, props.getTestTimeout(), qn);
    }

    // ======================= 工具 =======================

    Set<String> csv(String s) {
        if (s == null || s.isBlank()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        Arrays.stream(s.split(",")).map(String::trim).filter(x -> !x.isEmpty()).forEach(out::add);
        return out;
    }

    Map<String, String> codeMap(String s) {
        if (s == null || s.isBlank()) {
            return Map.of();
        }
        return json.readValue(s, MAP);
    }

    private static byte[] ascii(String s) {
        return s == null ? null : s.getBytes(StandardCharsets.US_ASCII);
    }

    /** 测试用：等到所有积压都处理完。 */
    TargetRuntime runtime(long targetId) {
        return runtimes.get(targetId);
    }

    QnGenerator qn() {
        return qn;
    }
}
