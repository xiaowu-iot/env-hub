package io.github.xiaowuiot.env.ai.patrol;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 运维值守的配置。巡检跟随 platform 角色，不跟随 AI 总开关。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
@EnableConfigurationProperties(PatrolProperties.class)
public class PatrolConfiguration {
}
