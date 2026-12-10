package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.DeviceDirectory;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.platform.org.OrgReferenceCheck;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.github.xiaowuiot.env.platform.security.SiteOrgLookup;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 台账的装配：站点 → 组织的查找（数据权限用）、删除组织前检查站点。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
class LedgerConfiguration {

    @Bean
    LedgerSupport ledgerSupport(SiteRepository sites, DataScopeResolver scopes, DeviceDirectory directory,
                                AccessGuard guard) {
        return new LedgerSupport(sites, scopes, directory, guard);
    }

    @Bean
    SiteOrgLookup siteOrgLookup(SiteRepository sites) {
        return siteId -> sites.findById(siteId).map(Site::getOrgId);
    }

    @Bean
    OrgReferenceCheck siteOrgReference(SiteRepository sites) {
        return new OrgReferenceCheck() {
            @Override
            public String label() {
                return Messages.get("platform.entity.site");
            }

            @Override
            public boolean referenced(long orgId) {
                return sites.existsByOrgId(orgId);
            }
        };
    }
}
