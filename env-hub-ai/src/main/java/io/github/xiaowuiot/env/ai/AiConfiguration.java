package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * AI 与 Agent 模块主配置。AI 是在平台之上做事（查台账、下命令都要平台的服务和权限），所以跟随 {@code platform} 角色。
 * <p>
 * 模块内组件各自带 {@code @ConditionalOnHubRole(PLATFORM)}，由应用的组件扫描发现。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
@EnableConfigurationProperties(AiProperties.class)
public class AiConfiguration {
}
