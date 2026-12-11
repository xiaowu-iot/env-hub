package io.github.xiaowuiot.env.platform.validity;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.data.FactorCatalog;
import io.github.xiaowuiot.env.platform.data.SiteFactors;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.RecordStore;
import io.github.xiaowuiot.env.platform.lease.Leases;
import io.github.xiaowuiot.env.platform.ledger.SiteRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
@EnableConfigurationProperties(ValidityProperties.class)
class ValidityConfiguration {

    @Bean
    ValidityService validityService(JdbcTemplate jdbc, DataTables tables, DauCatalog daus, SiteFactors siteFactors,
                                    DataScopes scopes, SiteRepository sites, ValidityProperties props, Clock clock,
                                    ZoneId zone, TransactionTemplate tx, FactorCatalog factors, RecordStore records,
                                    ObjectProvider<ValidityListener> listeners, Leases leases) {
        return new ValidityService(jdbc, tables, daus, siteFactors, scopes, sites, props, clock, zone, tx, factors,
                records, () -> listeners.orderedStream().toList(), leases);
    }
}
