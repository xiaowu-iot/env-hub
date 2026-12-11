package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.platform.data.export.DataExportService;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.lease.Leases;
import io.github.xiaowuiot.env.platform.ledger.LedgerSupport;
import io.github.xiaowuiot.env.platform.ledger.SiteRepository;
import io.github.xiaowuiot.env.platform.org.OrganizationRepository;
import io.github.xiaowuiot.env.platform.data.store.RecordStore;
import io.github.xiaowuiot.env.platform.data.store.SiteInfoStore;
import io.github.xiaowuiot.env.platform.data.store.StatStore;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 监测数据的装配：分表、入库、最新值缓存、保留清理。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
@EnableConfigurationProperties(DataProperties.class)
public class DataConfiguration {

    @Bean
    DataTables dataTables(JdbcTemplate jdbc, Clock clock, DataProperties props,
                          ObjectProvider<MeterRegistry> meters) {
        DataTables tables = new DataTables(jdbc, clock, props.getMaxPastDays(), props.getMaxFutureDays());
        // 数据时间不合理、没入库的行数
        meters.ifAvailable(m -> FunctionCounter.builder("eh.data.rejected", tables, DataTables::rejected)
                .register(m));
        return tables;
    }

    @Bean
    DauCatalog dauCatalog(JdbcTemplate jdbc) {
        return new DauCatalog(jdbc);
    }

    @Bean
    FactorCatalog factorCatalog(JdbcTemplate jdbc, Clock clock) {
        return new FactorCatalog(jdbc, clock);
    }

    @Bean
    RecordStore recordStore(JdbcTemplate jdbc, DataTables tables, TransactionTemplate tx, JsonMapper json) {
        return new RecordStore(jdbc, tables, tx, json);
    }

    @Bean
    StatStore statStore(JdbcTemplate jdbc, DataTables tables, TransactionTemplate tx) {
        return new StatStore(jdbc, tables, tx);
    }

    @Bean
    SiteInfoStore siteInfoStore(JdbcTemplate jdbc, TransactionTemplate tx) {
        return new SiteInfoStore(jdbc, tx);
    }

    @Bean
    LatestValues latestValues(JdbcTemplate jdbc, DataTables tables, RecordStore records, Clock clock,
                              DataProperties props) {
        return new LatestValues(jdbc, tables, records, clock, props.getLatestFutureTolerance());
    }

    @Bean(destroyMethod = "close")
    DataIngestor dataIngestor(EventBus bus, DauCatalog daus, FactorCatalog factors, LatestValues latest,
                              RecordStore records, StatStore stats, SiteInfoStore siteInfo, JdbcTemplate jdbc,
                              ProtocolZone zone, JsonMapper json, ObjectProvider<MeterRegistry> meters,
                              DataProperties props, ObjectProvider<DataHook> hooks) {
        return new DataIngestor(bus, daus, factors, latest, records, stats, siteInfo, jdbc, zone, json,
                meters.getIfAvailable(), props.getQueueCapacity(), () -> hooks.orderedStream().toList());
    }

    @Bean
    DataRetentionJob dataRetentionJob(DataTables tables, DataProperties props, Clock clock, JdbcTemplate jdbc,
                                      Leases leases) {
        return new DataRetentionJob(tables, props, clock, jdbc, leases);
    }

    @Bean
    SiteFactors siteFactors(JdbcTemplate jdbc) {
        return new SiteFactors(jdbc);
    }

    @Bean
    DataScopes dataScopes(LedgerSupport support, DauCatalog daus) {
        return new DataScopes(support, daus);
    }

    @Bean
    DataQueryService dataQueryService(JdbcTemplate jdbc, DataTables tables, DauCatalog daus, FactorCatalog factors,
                                      LatestValues latest, RecordStore records, SiteFactors siteFactors,
                                      DataScopes scopes, SiteRepository sites, OrganizationRepository orgs,
                                      DataProperties props) {
        return new DataQueryService(jdbc, tables, daus, factors, latest, records, siteFactors, scopes, sites, orgs,
                props.getQueryMaxSpan());
    }

    @Bean
    DataExportService dataExportService(JdbcTemplate jdbc, DataTables tables, DauCatalog daus,
                                        FactorCatalog factors, LatestValues latest, RecordStore records,
                                        SiteFactors siteFactors, DataScopes scopes, ZoneId zone,
                                        DataProperties props) {
        return new DataExportService(jdbc, tables, daus, factors, latest, records, siteFactors, scopes, zone, props);
    }
}
