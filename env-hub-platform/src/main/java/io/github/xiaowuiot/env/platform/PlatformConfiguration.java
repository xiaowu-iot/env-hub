package io.github.xiaowuiot.env.platform;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * 平台模块主配置：只在启用 {@code platform} 角色时装配。
 * <p>
 * 模块内的组件按功能分包（{@code security}、{@code device}、{@code shadow}、{@code track}……），
 * 每个组件都带 {@code @ConditionalOnHubRole(PLATFORM)}：组件扫描从应用入口包开始，单靠这里的条件拦不住它们。
 * 例外是 {@code web} 包里的通用 Web 基础设施（异常处理、Jackson、OpenAPI、跨域），所有角色共用。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
@EnableConfigurationProperties(PlatformProperties.class)
@EnableScheduling
@EnableTransactionManagement
public class PlatformConfiguration {
}
