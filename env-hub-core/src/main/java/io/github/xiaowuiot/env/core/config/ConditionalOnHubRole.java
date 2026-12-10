package io.github.xiaowuiot.env.core.config;

import org.springframework.context.annotation.Conditional;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 只有启用了指定角色才装配。{@code eh.roles} 没配置时视为全部启用。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Conditional(OnHubRoleCondition.class)
public @interface ConditionalOnHubRole {

    HubRole value();
}
