package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.ai.mcp.McpKeyService;
import io.github.xiaowuiot.env.ai.model.HttpChatClient;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.OutboundAddressPolicy;
import io.github.xiaowuiot.env.platform.org.OrgReferenceCheck;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.json.JsonMapper;

/**
 * AI 与 Agent 模块主配置。AI 是在平台之上做事（查台账、下命令都要平台的服务和权限），所以跟随 {@code platform} 角色。
 * <p>
 * 模块内组件各自带 {@code @ConditionalOnHubRole(PLATFORM)}，由应用的组件扫描发现。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
@EnableConfigurationProperties(AiProperties.class)
public class AiConfiguration {

    /**
     * 总开关拦截的范围：AI 接口全部拦，除了状态接口（前端靠它知道要不要显示入口）
     * 和运维值守（规则巡检不依赖模型，由 {@code eh.ai.patrol.enabled} 单独控制）。
     */
    @Bean
    WebMvcConfigurer aiGateInterceptor(AiGate gate) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(gate).addPathPatterns("/api/v1/ai/**")
                        .excludePathPatterns("/api/v1/ai/status", "/api/v1/ai/patrol-reports", "/api/v1/ai/patrol-reports/**",
                                "/api/v1/ai/patrol-findings/**");
            }
        };
    }

    /** 默认用 JDK HttpClient 直连模型接口；模型地址每次调用都过出站检查。 */
    @Bean(destroyMethod = "close")
    HttpChatClient httpChatClient(AiProperties props, JsonMapper json) {
        return new HttpChatClient(props.getModel(), new OutboundAddressPolicy(props.getOutbound()), json);
    }

    /** 组织下还有 MCP 密钥时不让删组织。 */
    @Bean
    OrgReferenceCheck mcpKeyOrgReference(McpKeyService keys) {
        return new OrgReferenceCheck() {
            @Override
            public String label() {
                return Messages.get("ai.mcpKey.name");
            }

            @Override
            public boolean referenced(long orgId) {
                return keys.referencesOrg(orgId);
            }
        };
    }
}
