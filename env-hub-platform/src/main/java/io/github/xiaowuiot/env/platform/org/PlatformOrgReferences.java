package io.github.xiaowuiot.env.platform.org;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.notify.NotifyConfigService;
import io.github.xiaowuiot.env.platform.user.UserRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 平台自带数据对组织的引用检查：用户、通知渠道和策略。站点、数采仪的检查由台账各自注册。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
class PlatformOrgReferences {

    @Bean
    OrgReferenceCheck userOrgReference(UserRepository users) {
        return new OrgReferenceCheck() {
            @Override
            public String label() {
                return Messages.get("platform.entity.user");
            }

            @Override
            public boolean referenced(long orgId) {
                return users.existsByOrgId(orgId);
            }
        };
    }

    @Bean
    OrgReferenceCheck notifyOrgReference(NotifyConfigService notify) {
        return new OrgReferenceCheck() {
            @Override
            public String label() {
                return Messages.get("platform.entity.notifyConfig");
            }

            @Override
            public boolean referenced(long orgId) {
                return notify.referencesOrg(orgId);
            }
        };
    }
}
