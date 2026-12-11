package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.org.OrgHierarchy;
import io.github.xiaowuiot.env.platform.org.OrganizationRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 规则簿：启用的规则编译后放在内存里，判断时不查库。规则改动在事务提交后立即重新编译（不用重启）；
 * 集群下别的节点改的靠引擎的定时刷新同步。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class RuleBook {

    static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    private final AlarmRuleRepository rules;
    private final OrganizationRepository orgs;
    private final OrgHierarchy hierarchy;
    private final JsonMapper json;
    private volatile Map<RuleType, List<CompiledRule>> byType = Map.of();
    private volatile Map<Long, CompiledRule> byId = Map.of();

    public RuleBook(AlarmRuleRepository rules, OrganizationRepository orgs, OrgHierarchy hierarchy, JsonMapper json) {
        this.rules = rules;
        this.orgs = orgs;
        this.hierarchy = hierarchy;
        this.json = json;
    }

    /** 某类型的启用规则。 */
    public List<CompiledRule> rules(RuleType type) {
        return byType.getOrDefault(type, List.of());
    }

    public Optional<CompiledRule> find(long id) {
        return Optional.ofNullable(byId.get(id));
    }

    public int ruleCount() {
        return byId.size();
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onChanged(RulesChanged e) {
        rebuildQuietly();
    }

    public void rebuildQuietly() {
        try {
            rebuild();
        } catch (RuntimeException e) {
            log.warn("编译报警规则失败，沿用旧规则：{}", e.toString());
        }
    }

    public synchronized void rebuild() {
        Map<RuleType, List<CompiledRule>> types = new EnumMap<>(RuleType.class);
        Map<Long, CompiledRule> ids = new LinkedHashMap<>();
        for (AlarmRule r : rules.findAll()) {
            if (!r.isEnabled()) {
                continue;
            }
            CompiledRule c = compile(r);
            if (c != null) {
                types.computeIfAbsent(c.type(), k -> new ArrayList<>()).add(c);
                ids.put(c.id(), c);
            }
        }
        types.replaceAll((k, v) -> List.copyOf(v));
        byType = Map.copyOf(types);
        byId = Map.copyOf(ids);
    }

    CompiledRule compile(AlarmRule r) {
        RuleType type = RuleType.of(r.getRuleType());
        if (type == null) {
            log.warn("报警规则 {} 的类型 {} 不认识，已跳过", r.getName(), r.getRuleType());
            return null;
        }
        long owner = r.getOwnerOrgId() == null ? 1L : r.getOwnerOrgId();
        Set<Long> orgSet = null;
        if ("ALL".equals(r.getScope())) {
            boolean top = orgs.findById(owner).map(o -> o.getParentId() == null).orElse(false);
            orgSet = top ? null : Set.copyOf(hierarchy.subtree(owner));
        }
        return new CompiledRule(r.getId(), r.getName(), type, r.getScope(), Set.copyOf(r.getScopeIds()), orgSet,
                owner, RuleParams.lenient(type, parse(r.getParams())), clampLevel(r.getLevel()));
    }

    Map<String, Object> parse(String text) {
        if (text == null || text.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(text, MAP);
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    static int clampLevel(int level) {
        return Math.max(1, Math.min(3, level));
    }
}
