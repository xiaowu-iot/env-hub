package io.github.xiaowuiot.env.platform.backfill;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.lease.Leases;
import io.github.xiaowuiot.env.platform.validity.ValidityService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
@EnableConfigurationProperties(BackfillProperties.class)
class BackfillConfiguration {

    @Bean
    BackfillService backfillService(JdbcTemplate jdbc, DauCatalog daus, DataScopes scopes, ValidityService validity,
                                    BackfillProperties props,
                                    ProtocolZone zone, Clock clock) {
        return new BackfillService(jdbc, daus, scopes, validity, zone, clock, props);
    }

    /** 命令网关由接入角色提供，没有时（平台单独部署）任务只排队不下发。 */
    @Bean(destroyMethod = "close")
    BackfillScheduler backfillScheduler(JdbcTemplate jdbc, ObjectProvider<CommandGateway> gateway,
                                        ValidityService validity, BackfillService service, BackfillProperties props,
                                        ProtocolZone protocolZone, ZoneId zone, Clock clock, Leases leases) {
        return new BackfillScheduler(jdbc, gateway::getIfAvailable, validity, service, props, protocolZone, zone,
                clock, leases);
    }
}
