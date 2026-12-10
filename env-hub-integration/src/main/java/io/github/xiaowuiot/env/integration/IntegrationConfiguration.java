package io.github.xiaowuiot.env.integration;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 平台互联模块主配置：数据推送中心、HJ 212 转发。只在启用了 {@code integration} 角色的进程里装配。
 * <p>
 * 模块里的组件（服务、控制器）各自带 {@code @ConditionalOnHubRole(INTEGRATION)}，由应用的组件扫描发现；
 * 这里只放模块内共享的基础设施。开放接口令牌的管理跟随平台角色（要用平台的登录身份和数据权限）。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.INTEGRATION)
@EnableConfigurationProperties(IntegrationProperties.class)
public class IntegrationConfiguration {

    /** 出站地址检查。 */
    @Bean
    OutboundGuard integrationOutboundGuard(IntegrationProperties props) {
        return new OutboundGuard(props.getOutbound());
    }
}
