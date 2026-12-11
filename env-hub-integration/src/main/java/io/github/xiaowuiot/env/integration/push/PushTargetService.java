package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.integration.push.PushDtos.RedeliverRequest;
import io.github.xiaowuiot.env.integration.push.PushDtos.TargetForm;
import io.github.xiaowuiot.env.integration.push.PushDtos.TargetView;
import io.github.xiaowuiot.env.integration.push.PushDtos.TestResult;
import io.github.xiaowuiot.env.integration.push.deliver.Deliverer;
import io.github.xiaowuiot.env.integration.push.deliver.DelivererFactory;
import io.github.xiaowuiot.env.integration.push.outbox.JdbcOutboxStore;
import io.github.xiaowuiot.env.integration.push.outbox.OutboxStore;
import io.github.xiaowuiot.env.integration.support.ConfigChanged;
import io.github.xiaowuiot.env.integration.support.RecentErrors;
import io.github.xiaowuiot.env.integration.support.ScopeGuard;
import io.github.xiaowuiot.env.platform.common.DataScope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 推送目标的管理：增删改查、启停、测试连通、统计、死信。
 * <p>
 * 推送目标是全平台共用的配置：增删改、启停、测试、重投只允许不受数据范围限制的用户（{@link ScopeGuard#requireUnrestricted()}）。
 * 受限用户看不到目标列表、统计和失败明细（链路名称、错误里有对端地址），投递日志和死信只看本组织站点的、不带错误信息。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.INTEGRATION)
public class PushTargetService {

    private final PushTargetRepository targets;
    private final PushSubscriptionRepository subscriptions;
    private final PushTargetCodec codec;
    private final DelivererFactory deliverers;
    private final ObjectProvider<PushDispatcher> dispatcher;
    private final ApplicationEventPublisher events;
    private final IntegrationProperties props;
    private final Clock clock;
    private final OutboxStore outbox;
    private final PushStatStore stats;
    private final ScopeGuard scopes;

    public PushTargetService(PushTargetRepository targets, PushSubscriptionRepository subscriptions,
                             PushTargetCodec codec, DelivererFactory deliverers, ObjectProvider<PushDispatcher> dispatcher,
                             ApplicationEventPublisher events, IntegrationProperties props, Clock clock,
                             JdbcTemplate jdbc, ScopeGuard scopes) {
        this.targets = targets;
        this.subscriptions = subscriptions;
        this.codec = codec;
        this.deliverers = deliverers;
        this.dispatcher = dispatcher;
        this.events = events;
        this.props = props;
        this.clock = clock;
        this.outbox = new JdbcOutboxStore(jdbc, clock);
        this.stats = new PushStatStore(jdbc);
        this.scopes = scopes;
    }

    /** 目标列表；受限用户看不到（返回空）。 */
    @Transactional(readOnly = true)
    public List<TargetView> list() {
        if (!scopes.unrestricted()) {
            return List.of();
        }
        return targets.findAll().stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public TargetView get(long id) {
        scopes.requireUnrestricted();
        return view(find(id));
    }

    @Transactional
    public TargetView create(TargetForm form) {
        scopes.requireUnrestricted();
        if (targets.existsByName(form.name().trim())) {
            throw BizException.i18n(IntegrationError.NAME_EXISTS, "push.target.nameExists", form.name());
        }
        validate(form.config());
        PushTarget t = new PushTarget();
        // 先定行 ID：秘密字段加密时绑定这一行
        t.setId(Ids.next());
        apply(t, form, form.config());
        targets.save(t);
        changed(t.getId());
        log.info("新建推送目标 {}（{}）", t.getName(), t.getType());
        return view(t);
    }

    @Transactional
    public TargetView update(long id, TargetForm form) {
        scopes.requireUnrestricted();
        PushTarget t = find(id);
        if (targets.existsByNameAndIdNot(form.name().trim(), id)) {
            throw BizException.i18n(IntegrationError.NAME_EXISTS, "push.target.nameExists", form.name());
        }
        // 秘密字段只写不读：表单里没改（空或打码）的沿用库里的；换了地址的要求重新填写，不能把旧秘密发给新地址
        PushTargetConfig config = form.config().keepSecretsFrom(codec.read(t));
        validate(config);
        apply(t, form, config);
        targets.saveAndFlush(t);
        changed(id);
        return view(t);
    }

    @Transactional
    public void delete(long id) {
        scopes.requireUnrestricted();
        PushTarget t = find(id);
        subscriptions.deleteAll(subscriptions.findByTargetId(id));
        targets.delete(t);
        int dropped = outbox.deleteByTarget(id);
        stats.deleteByTarget(id);
        changed(id);
        log.info("删除推送目标 {}，清理 outbox {} 条", t.getName(), dropped);
    }

    @Transactional
    public TargetView setEnabled(long id, boolean enabled) {
        scopes.requireUnrestricted();
        PushTarget t = find(id);
        t.setEnabled(enabled);
        targets.saveAndFlush(t);
        changed(id);
        return view(t);
    }

    /** 测试未保存的配置（新建前点「测试」）。秘密字段为打码值时，用 baseId 对应目标里存的值。 */
    public TestResult test(PushTargetConfig config, Long baseId) {
        scopes.requireUnrestricted();
        PushTargetConfig effective = baseId == null ? config : config.keepSecretsFrom(codec.read(find(baseId)));
        validate(effective);
        return send(effective, "env-hub-test-" + Ids.next());
    }

    /** 格式校验 + 出站地址检查（不允许指向本机、内网，除非配置放行）。 */
    private void validate(PushTargetConfig config) {
        config.validate();
        deliverers.checkAddress(config);
    }

    public TestResult test(long id) {
        scopes.requireUnrestricted();
        PushTarget t = find(id);
        return send(codec.read(t), "env-hub-push-" + id + "-test");
    }

    /** 真的发一条测试消息，返回结果和耗时。 */
    private TestResult send(PushTargetConfig config, String clientId) {
        long id = Ids.next();
        Instant now = clock.instant();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", String.valueOf(id));
        payload.put("type", "test");
        payload.put("occurredAt", now.toString());
        payload.put("data", Map.of("message", Messages.get("push.test.message")));
        PushMessage message = new PushMessage(id, 0, null, "test", "test", null, now,
                codec.json().writeValueAsString(payload), 0);
        try (Deliverer d = deliverers.create(config, clientId)) {
            Deliverer.Result r = d.deliver(List.of(message));
            return new TestResult(r.success(), r.latency().toMillis(), r.success() ? Messages.get("push.test.ok") : r.error(),
                    String.valueOf(id));
        } catch (RuntimeException e) {
            return new TestResult(false, 0, e.getMessage(), String.valueOf(id));
        }
    }

    // ---------------- 统计 ----------------

    public List<PushStatStore.Minute> minuteStats(long id, Instant from, Instant to) {
        scopes.requireUnrestricted();
        find(id);
        Instant end = to == null ? clock.instant() : to;
        Instant start = from == null ? end.minus(Duration.ofHours(1)) : from;
        if (Duration.between(start, end).compareTo(Duration.ofDays(7)) > 0) {
            throw BizException.badRequest(Messages.get("push.stats.maxDays"));
        }
        return stats.query(id, start, end);
    }

    /** 统计汇总：一个目标或全部目标，默认最近 1 小时，最长 7 天。全平台的数字，只给不受限用户。 */
    public PushDtos.StatsView statsSummary(Long targetId, Instant from, Instant to) {
        scopes.requireUnrestricted();
        Instant end = to == null ? clock.instant() : to;
        Instant start = from == null ? end.minus(Duration.ofHours(1)) : from;
        if (Duration.between(start, end).compareTo(Duration.ofDays(7)) > 0) {
            throw BizException.badRequest(Messages.get("push.stats.maxDays"));
        }
        List<PushStatStore.Minute> minutes = targetId == null ? stats.queryAll(start, end)
                : minuteStats(targetId, start, end);
        long success = 0;
        long failure = 0;
        long dead = 0;
        long spilled = 0;
        double latencyTotal = 0;
        long latencySamples = 0;
        for (PushStatStore.Minute m : minutes) {
            success += m.success();
            failure += m.failure();
            dead += m.dead();
            spilled += m.spilled();
            // 每分钟的平均耗时按这一分钟的投递次数加权
            long samples = m.success() + m.failure();
            latencyTotal += m.avgLatencyMs() * samples;
            latencySamples += samples;
        }
        return new PushDtos.StatsView(targetId, start, end, success, failure, dead, spilled,
                latencySamples == 0 ? 0 : latencyTotal / latencySamples, minutes);
    }

    public List<RecentErrors.Entry> recentFailures(long id) {
        scopes.requireUnrestricted();
        find(id);
        PushDispatcher d = dispatcher.getIfAvailable();
        return d == null ? List.of() : d.recentFailures(id);
    }

    // ---------------- 死信 ----------------

    /** 死信；受限用户只看本组织站点的（没挂站点的看不到），不带错误信息。 */
    public PageResult<OutboxStore.DeadLetter> deadLetters(Long targetId, Instant from, Instant to, int page, int size) {
        DataScope scope = scopes.scope();
        PageResult<OutboxStore.DeadLetter> result = outbox.deadLetters(targetId, from, to, Math.max(1, page),
                Math.clamp(size, 1, 200), scope.unrestricted() ? null : scope.orgIds());
        if (scope.unrestricted()) {
            return result;
        }
        return new PageResult<>(result.items().stream().map(d -> new OutboxStore.DeadLetter(d.id(), d.targetId(),
                d.subscriptionId(), d.eventType(), d.mn(), d.siteId(), d.occurredAt(), d.attempts(), null, d.payload(),
                d.createdAt(), d.updatedAt())).toList(), result.total(), result.page(), result.size());
    }

    public void redeliver(long messageId) {
        scopes.requireUnrestricted();
        if (!outbox.redeliver(messageId, clock.instant())) {
            throw BizException.notFound(Messages.get("push.deadLetter"));
        }
        hint(null);
    }

    public int redeliver(RedeliverRequest request) {
        scopes.requireUnrestricted();
        if (!request.to().isAfter(request.from())) {
            throw BizException.badRequest(Messages.get("push.range.endAfterStart"));
        }
        int n = outbox.redeliver(request.targetId(), request.from(), request.to(), clock.instant());
        hint(request.targetId());
        log.info("按时间段重新投递死信 {} 条（目标 {}，{} ~ {}）", n, request.targetId(), request.from(), request.to());
        return n;
    }

    // ---------------- 投递日志（outbox） ----------------

    /** 投递日志；受限用户只看本组织站点的（没挂站点的看不到），不带错误信息。 */
    public PageResult<OutboxStore.Record> outbox(Long targetId, String status, Instant from, Instant to, int page,
                                                 int size) {
        DataScope scope = scopes.scope();
        PageResult<OutboxStore.Record> result = outbox.page(targetId, status, from, to, Math.max(1, page),
                Math.clamp(size, 1, 200), scope.unrestricted() ? null : scope.orgIds());
        if (scope.unrestricted()) {
            return result;
        }
        return new PageResult<>(result.items().stream().map(r -> new OutboxStore.Record(r.id(), r.targetId(),
                r.subscriptionId(), r.eventType(), r.mn(), r.siteId(), r.occurredAt(), r.status(), r.attempts(),
                r.nextAttemptAt(), null, r.payload(), r.createdAt(), r.updatedAt())).toList(), result.total(),
                result.page(), result.size());
    }

    /** 立即重试一条：死信重新排队，待重发的提前到现在。 */
    public void retry(long messageId) {
        scopes.requireUnrestricted();
        Long targetId = outbox.retryNow(messageId, clock.instant());
        if (targetId == null) {
            throw BizException.notFound(Messages.get("push.outboxEntry"));
        }
        hint(targetId);
    }

    // ---------------- 内部 ----------------

    private void hint(Long targetId) {
        PushDispatcher d = dispatcher.getIfAvailable();
        if (d != null) {
            d.hintOutbox(targetId);
        }
    }

    private void apply(PushTarget t, TargetForm form, PushTargetConfig config) {
        t.setName(form.name().trim());
        t.setType(config.typeCode());
        t.setConfig(codec.write(config, t.getId()));
        if (form.enabled() != null) {
            t.setEnabled(form.enabled());
        }
        t.setRateLimit(form.rateLimit() == null ? 0 : form.rateLimit());
        t.setMaxAttempts(form.maxAttempts() == null ? props.getPush().getMaxAttempts() : form.maxAttempts());
        t.setRemark(form.remark());
    }

    private PushTarget find(long id) {
        return targets.findById(id).orElseThrow(() -> new BizException(IntegrationError.TARGET_NOT_FOUND));
    }

    private void changed(Long id) {
        events.publishEvent(new ConfigChanged(ConfigChanged.Area.PUSH, id));
    }

    private TargetView view(PushTarget t) {
        PushDispatcher d = dispatcher.getIfAvailable();
        return new TargetView(t.getId(), t.getName(), t.getType(), codec.masked(t), t.isEnabled(), t.getRateLimit(),
                t.getMaxAttempts(), t.getRemark(), subscriptions.countByTargetId(t.getId()), t.getCreatedAt(),
                t.getUpdatedAt(), d == null ? null : d.runtime(t.getId()));
    }
}
