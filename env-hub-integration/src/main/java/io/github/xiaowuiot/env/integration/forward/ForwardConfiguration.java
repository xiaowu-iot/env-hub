package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * HJ 212 转发用到的存储组件。只开互联角色（没有平台角色）时监测数据分表的工具类自己建一个。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.INTEGRATION)
public class ForwardConfiguration {

    @Bean
    OutboxStore forwardOutboxStore(JdbcTemplate jdbc) {
        return new OutboxStore(jdbc);
    }

    @Bean
    ForwardDevices forwardDevices(JdbcTemplate jdbc, SecretFields secrets) {
        return new ForwardDevices(jdbc, secrets);
    }

    @Bean
    HistoryReader forwardHistoryReader(JdbcTemplate jdbc, ObjectProvider<DataTables> tables, JsonMapper json) {
        return new HistoryReader(jdbc, tables.getIfAvailable(() -> new DataTables(jdbc)), json);
    }
}
