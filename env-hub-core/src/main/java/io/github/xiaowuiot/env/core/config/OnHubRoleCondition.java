package io.github.xiaowuiot.env.core.config;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.util.List;
import java.util.Locale;
import java.util.Map;

class OnHubRoleCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Map<String, Object> attrs = metadata.getAnnotationAttributes(ConditionalOnHubRole.class.getName());
        HubRole role = (HubRole) attrs.get("value");
        List<String> roles = Binder.get(context.getEnvironment())
                .bind("eh.roles", org.springframework.boot.context.properties.bind.Bindable.listOf(String.class))
                .orElse(List.of());
        boolean enabled = roles.isEmpty()
                || roles.stream().anyMatch(r -> r.trim().toUpperCase(Locale.ROOT).equals(role.name()));
        return enabled ? ConditionOutcome.match("角色 " + role + " 已启用")
                : ConditionOutcome.noMatch("角色 " + role + " 未启用，eh.roles=" + roles);
    }
}
