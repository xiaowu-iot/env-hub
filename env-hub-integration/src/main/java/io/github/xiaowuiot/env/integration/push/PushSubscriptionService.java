package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.integration.push.PushDtos.DataTypeView;
import io.github.xiaowuiot.env.integration.push.PushDtos.PreviewRequest;
import io.github.xiaowuiot.env.integration.push.PushDtos.PreviewResult;
import io.github.xiaowuiot.env.integration.push.PushDtos.SubscriptionForm;
import io.github.xiaowuiot.env.integration.push.PushDtos.SubscriptionView;
import io.github.xiaowuiot.env.integration.support.ConfigChanged;
import io.github.xiaowuiot.env.integration.support.ScopeGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 推送订阅的管理和预览。保存时就编译一遍过滤条件和模板，写错了当场报错，不会等到运行时才发现。
 */
@Service
@ConditionalOnHubRole(HubRole.INTEGRATION)
@RequiredArgsConstructor
public class PushSubscriptionService {

    private final PushSubscriptionRepository subscriptions;
    private final PushTargetRepository targets;
    private final PushTargetCodec codec;
    private final ScopeGuard scopeGuard;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    /** 订阅列表；受限用户只看范围和自己的数据范围有交集的，不带目标名称。 */
    @Transactional(readOnly = true)
    public List<SubscriptionView> list(Long targetId) {
        boolean all = scopeGuard.unrestricted();
        Map<Long, String> names = all ? targets.findAll().stream()
                .collect(Collectors.toMap(PushTarget::getId, PushTarget::getName)) : Map.of();
        List<PushSubscription> list = targetId == null ? subscriptions.findAll() : subscriptions.findByTargetId(targetId);
        return list.stream().filter(s -> all || scopeGuard.related(PushTargetCodec.scope(s)))
                .map(s -> view(s, names.get(s.getTargetId()))).toList();
    }

    @Transactional(readOnly = true)
    public SubscriptionView get(long id) {
        PushSubscription s = find(id);
        if (!scopeGuard.unrestricted()) {
            if (!scopeGuard.related(PushTargetCodec.scope(s))) {
                throw new BizException(IntegrationError.SCOPE_FORBIDDEN);
            }
            return view(s, null);
        }
        return view(s, targets.findById(s.getTargetId()).map(PushTarget::getName).orElse(null));
    }

    @Transactional
    public SubscriptionView create(SubscriptionForm form) {
        scopeGuard.requireUnrestricted();
        PushSubscription s = new PushSubscription();
        apply(s, form);
        subscriptions.save(s);
        changed(s.getId());
        return get(s.getId());
    }

    @Transactional
    public SubscriptionView update(long id, SubscriptionForm form) {
        scopeGuard.requireUnrestricted();
        PushSubscription s = find(id);
        apply(s, form);
        subscriptions.saveAndFlush(s);
        changed(id);
        return get(id);
    }

    @Transactional
    public void delete(long id) {
        scopeGuard.requireUnrestricted();
        subscriptions.delete(find(id));
        changed(id);
    }

    @Transactional
    public SubscriptionView setEnabled(long id, boolean enabled) {
        scopeGuard.requireUnrestricted();
        PushSubscription s = find(id);
        s.setEnabled(enabled);
        subscriptions.saveAndFlush(s);
        changed(id);
        return get(id);
    }

    /** 拿一条该类型的样例事件，按因子、过滤条件和模板渲染给用户看。 */
    public PreviewResult preview(PreviewRequest request) {
        EventType type = eventType(request.eventType());
        HubEvent sample = SampleEvents.of(type, clock.instant());
        Map<String, Object> standard = StandardMessages.withId(StandardMessages.render(sample), 1_234_567_890_123L);
        Map<String, Object> picked = StandardMessages.onlyFactors(standard,
                request.factorCodes() == null ? Set.of() : request.factorCodes());
        boolean matched = picked != null && SubscriptionIndex.allOf(request.filters()).test(picked);
        Map<String, Object> rendered = codec.compileTemplate(request.template())
                .apply(picked != null ? picked : standard);
        return new PreviewResult(matched, standard, rendered);
    }

    /** 可订阅的数据类型（事件类型）及各自的样例 data。 */
    public List<DataTypeView> dataTypes() {
        return Arrays.stream(EventType.values())
                .map(t -> new DataTypeView(t.code(), t.label(),
                        StandardMessages.data(SampleEvents.of(t, clock.instant()))))
                .toList();
    }

    private void apply(PushSubscription s, SubscriptionForm form) {
        if (!targets.existsById(form.targetId())) {
            throw new BizException(IntegrationError.TARGET_NOT_FOUND);
        }
        Set<EventType> types = form.eventTypes().stream().map(this::eventType)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(EventType.class)));
        Set<HubEvent.Period> periods = periods(form.periods());
        scopeGuard.check(form.scope());
        // 先编译一遍：条件写错（GT 配了非数字、IN 不是数组）当场报错
        SubscriptionIndex.allOf(form.filters());
        if (form.template() != null) {
            codec.compileTemplate(form.template());
        }
        Set<String> factors = form.factorCodes() == null ? Set.of() : form.factorCodes().stream().map(String::trim)
                .filter(c -> !c.isEmpty()).collect(Collectors.toCollection(LinkedHashSet::new));
        s.setName(form.name().trim());
        s.setTargetId(form.targetId());
        s.setEventTypes(PushTargetCodec.formatTypes(types));
        s.setScopeType(form.scope().type().name());
        s.setScopeIds(form.scope().idsText());
        s.setIncludeUnregistered(form.scope().includeUnregistered());
        s.setFactorCodes(PushTargetCodec.formatFactors(factors));
        s.setPeriods(PushTargetCodec.formatPeriods(periods));
        s.setFilters(codec.writeFilters(form.filters()));
        s.setTemplate(codec.writeTemplate(form.template()));
        if (form.enabled() != null) {
            s.setEnabled(form.enabled());
        }
        s.setRemark(form.remark());
    }

    private Set<HubEvent.Period> periods(Set<String> codes) {
        Set<HubEvent.Period> set = EnumSet.noneOf(HubEvent.Period.class);
        if (codes != null) {
            for (String c : codes) {
                try {
                    set.add(HubEvent.Period.valueOf(c.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException e) {
                    throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.unknownPeriod", c);
                }
            }
        }
        return set;
    }

    private EventType eventType(String code) {
        try {
            return EventType.ofCode(code);
        } catch (IllegalArgumentException e) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.unknownEventType", code);
        }
    }

    private PushSubscription find(long id) {
        return subscriptions.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("push.subscription")));
    }

    private void changed(Long id) {
        events.publishEvent(new ConfigChanged(ConfigChanged.Area.PUSH, id));
    }

    private SubscriptionView view(PushSubscription s, String targetName) {
        return new SubscriptionView(s.getId(), s.getName(), s.getTargetId(), targetName,
                PushTargetCodec.parseTypes(s.getEventTypes()).stream().map(EventType::code)
                        .collect(Collectors.toCollection(LinkedHashSet::new)),
                PushTargetCodec.scope(s), PushTargetCodec.parseFactors(s.getFactorCodes()),
                PushTargetCodec.parsePeriods(s.getPeriods()).stream().map(Enum::name)
                        .collect(Collectors.toCollection(LinkedHashSet::new)),
                codec.readFilters(s.getFilters()), codec.readTemplate(s.getTemplate()),
                s.isEnabled(), s.getRemark(), s.getCreatedAt(), s.getUpdatedAt());
    }
}
