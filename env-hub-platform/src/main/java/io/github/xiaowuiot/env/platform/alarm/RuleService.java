package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.org.OrganizationRepository;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 报警规则管理。改动在事务提交后通知规则簿重新编译（保存即生效）。
 * <p>
 * 规则归属创建人的组织：范围 ALL 指这个组织（含下级）的全部数采仪；SITE / DAU 只能选自己范围内的站点、数采仪。
 * 内置规则不能删、不能改类型，可以停用、改参数。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class RuleService {

    public static final Set<String> SCOPES = Set.of("ALL", "SITE", "DAU");

    /**
     * @param type     规则类型，见 /api/v1/alarm-rules/types
     * @param scope    ALL（默认）/ SITE / DAU
     * @param scopeIds SITE 时为站点 ID，DAU 时为数采仪 ID
     * @param params   参数，按类型；没给的用默认值
     * @param level    1 提示 2 一般 3 严重，默认 2
     */
    public record RuleForm(@NotBlank @Size(max = 64) String name, @NotBlank String type, String scope,
                           List<Long> scopeIds, Map<String, Object> params, @Min(1) @Max(3) Integer level,
                           Boolean enabled) {
    }

    public record RuleView(long id, String name, String type, String typeName, String scope, List<Long> scopeIds,
                           Map<String, Object> params, int level, boolean enabled, boolean builtin, long ownerOrgId,
                           String createdBy, Instant createdAt, Instant updatedAt) {
    }

    private final AlarmRuleRepository rules;
    private final RuleBook ruleBook;
    private final DataScopeResolver resolver;
    private final DataScopes scopes;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;
    private final OrganizationRepository orgs;

    public RuleService(AlarmRuleRepository rules, RuleBook ruleBook, DataScopeResolver resolver, DataScopes scopes,
                       JsonMapper json, ApplicationEventPublisher events, OrganizationRepository orgs) {
        this.orgs = orgs;
        this.rules = rules;
        this.ruleBook = ruleBook;
        this.resolver = resolver;
        this.scopes = scopes;
        this.json = json;
        this.events = events;
    }

    @Transactional(readOnly = true)
    public PageResult<RuleView> page(String type, Boolean enabled, String keyword, PageQuery page) {
        var spec = resolver.current().<AlarmRule>spec("ownerOrgId")
                .and(Specs.eq("ruleType", type == null ? null : type.trim().toUpperCase(Locale.ROOT)))
                .and(Specs.eq("enabled", enabled))
                .and(Specs.keyword(keyword, "name"));
        return PageQuery.result(rules.findAll(spec, page.pageable(Sort.by(Sort.Order.desc("builtin"),
                Sort.Order.asc("id")))), this::view);
    }

    @Transactional(readOnly = true)
    public RuleView get(long id) {
        return view(load(id));
    }

    @Transactional
    public long create(RuleForm form) {
        AlarmRule r = new AlarmRule();
        r.setOwnerOrgId(SecurityContexts.requirePrincipal().orgId());
        r.setCreatedBy(SecurityContexts.operatorName());
        apply(r, form);
        checkGlobal(r);
        long id = rules.save(r).getId();
        events.publishEvent(new RulesChanged("create " + id));
        return id;
    }

    @Transactional
    public void update(long id, RuleForm form) {
        AlarmRule r = load(id);
        if (r.isBuiltin() && !r.getRuleType().equalsIgnoreCase(form.type().trim())) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.alarmRule.builtinType");
        }
        checkGlobal(r);
        apply(r, form);
        checkGlobal(r);
        events.publishEvent(new RulesChanged("update " + id));
    }

    /**
     * 全局规则只允许不受限的用户建、改、删：范围 ALL 且属顶级组织的规则对全平台（含没挂站点的数采仪）生效；
     * 转发中断规则判断的是全平台的转发链路，报警里带链路名称和错误信息。
     */
    private void checkGlobal(AlarmRule r) {
        boolean forward = RuleType.FORWARD_DOWN.name().equals(r.getRuleType());
        boolean topLevel = "ALL".equals(r.getScope()) && r.getOwnerOrgId() != null
                && orgs.findById(r.getOwnerOrgId()).map(o -> o.getParentId() == null).orElse(false);
        if (forward || topLevel) {
            resolver.requireUnrestricted();
        }
    }

    @Transactional
    public void delete(long id) {
        AlarmRule r = load(id);
        checkGlobal(r);
        if (r.isBuiltin()) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.alarmRule.builtinDelete");
        }
        rules.delete(r);
        events.publishEvent(new RulesChanged("delete " + id));
    }

    public boolean referencesOrg(long orgId) {
        return rules.existsByOwnerOrgId(orgId);
    }

    private void apply(AlarmRule r, RuleForm form) {
        RuleType type = RuleType.of(form.type());
        if (type == null) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.alarmRule.unknownType", form.type());
        }
        RuleParams params = RuleParams.normalize(type, form.params());
        String scope = form.scope() == null || form.scope().isBlank() ? "ALL"
                : form.scope().trim().toUpperCase(Locale.ROOT);
        if (!SCOPES.contains(scope)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.alarmRule.badScope", form.scope());
        }
        Set<Long> ids = form.scopeIds() == null ? Set.of() : new LinkedHashSet<>(form.scopeIds());
        if ("ALL".equals(scope)) {
            ids = Set.of();
        } else if (ids.isEmpty()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.alarmRule.scopeIdsRequired");
        } else if (type == RuleType.FORWARD_DOWN) {
            // 转发链路不属于某台数采仪
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.alarmRule.forwardScope");
        } else if (ids.size() > 1000) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.alarmRule.tooManyScopeIds");
        } else {
            for (Long id : ids) {
                if ("SITE".equals(scope)) {
                    scopes.site(id);
                } else {
                    scopes.dau(id);
                }
            }
        }
        r.setName(form.name().trim());
        r.setRuleType(type.name());
        r.setScope(scope);
        r.setScopeIds(Set.copyOf(ids));
        r.setParams(json.writeValueAsString(params.asMap()));
        r.setLevel(form.level() == null ? 2 : form.level());
        r.setEnabled(form.enabled() == null || form.enabled());
    }

    private AlarmRule load(long id) {
        AlarmRule r = rules.findById(id)
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.alarmRule")));
        resolver.checkOrg(r.getOwnerOrgId());
        return r;
    }

    private RuleView view(AlarmRule r) {
        RuleType type = RuleType.of(r.getRuleType());
        Map<String, Object> params = type == null ? ruleBook.parse(r.getParams())
                : RuleParams.lenient(type, ruleBook.parse(r.getParams())).asMap();
        return new RuleView(r.getId(), r.getName(), r.getRuleType(), type == null ? r.getRuleType() : type.label(),
                r.getScope(), r.getScopeIds().stream().sorted().toList(), params, r.getLevel(), r.isEnabled(),
                r.isBuiltin(), r.getOwnerOrgId() == null ? 0 : r.getOwnerOrgId(), r.getCreatedBy(), r.getCreatedAt(),
                r.getUpdatedAt());
    }
}
