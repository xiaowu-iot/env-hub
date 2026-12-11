package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.org.OrgReferenceCheck;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 报警的配置项和对组织的引用检查（组织下还有报警规则时不能删）。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
@EnableConfigurationProperties(AlarmProperties.class)
class AlarmConfiguration {

    @Bean
    OrgReferenceCheck alarmRuleOrgReference(RuleService rules) {
        return new OrgReferenceCheck() {
            @Override
            public String label() {
                return Messages.get("platform.entity.alarmRule");
            }

            @Override
            public boolean referenced(long orgId) {
                return rules.referencesOrg(orgId);
            }
        };
    }
}
