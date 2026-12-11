package io.github.xiaowuiot.env.platform.lease;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.InetAddress;
import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
class LeaseConfiguration {

    @Bean(destroyMethod = "close")
    Leases leases(JdbcTemplate jdbc, Clock clock, PlatformProperties props, HubProperties hub) {
        PlatformProperties.Lease l = props.getLease();
        String holder = l.getHolder() != null && !l.getHolder().isBlank() ? l.getHolder().trim()
                : hostName() + "#" + hub.getNodeId();
        return new Leases(jdbc, clock, holder.length() > 160 ? holder.substring(0, 160) : holder, l.getTtl(),
                l.getRenewInterval(), l.isEnabled());
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "localhost";
        }
    }
}
