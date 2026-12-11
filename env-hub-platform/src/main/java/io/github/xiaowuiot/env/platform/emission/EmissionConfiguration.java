package io.github.xiaowuiot.env.platform.emission;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
class EmissionConfiguration {

    @Bean
    EmissionService emissionService(JdbcTemplate jdbc, DataScopes scopes, ZoneId zone, Clock clock) {
        return new EmissionService(jdbc, scopes, zone, clock);
    }
}
