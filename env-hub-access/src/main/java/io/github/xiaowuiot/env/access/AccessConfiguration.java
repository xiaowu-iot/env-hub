package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 接入模块主配置：只在启用 {@code access} 角色时装配。
 * <p>
 * 目前只有配置项；HJ 212 TCP 服务、会话、加解密、激活、命令跟踪在接上协议库 protocol-hj212 后加入，
 * 各组件按 {@link io.github.xiaowuiot.env.access} 下的子包放置。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.ACCESS)
@EnableConfigurationProperties({AccessProperties.class, MediaProperties.class})
public class AccessConfiguration {
}
