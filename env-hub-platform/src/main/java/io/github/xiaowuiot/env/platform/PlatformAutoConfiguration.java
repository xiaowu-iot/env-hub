package io.github.xiaowuiot.env.platform;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.security.SiteOrgLookup;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.context.annotation.Bean;

import java.util.Optional;

/**
 * 平台模块的兜底 Bean。都可以被应用自己的实现替换。
 */
@AutoConfiguration(after = JdbcTemplateAutoConfiguration.class)
public class PlatformAutoConfiguration {

    /** 站点台账还没装配时：任何站点都查不到所属组织（受限用户访问站点一律按不存在处理）。 */
    @Bean
    @ConditionalOnHubRole(HubRole.PLATFORM)
    @ConditionalOnMissingBean(SiteOrgLookup.class)
    SiteOrgLookup noSiteOrgLookup() {
        return siteId -> Optional.empty();
    }

    /**
     * 时间统一按 UTC 存进普通 TIMESTAMP 列。用 putIfAbsent，应用显式配置过的以应用为准。
     * 和自己用 JdbcTemplate 写的监测数据表保持同一套约定，跨库迁移时不受服务器时区影响。
     */
    @Bean
    HibernatePropertiesCustomizer envHubUtcTimestamps() {
        return props -> {
            props.putIfAbsent("hibernate.jdbc.time_zone", "UTC");
            props.putIfAbsent("hibernate.type.preferred_instant_jdbc_type", "TIMESTAMP");
        };
    }
}
