package io.github.xiaowuiot.env.integration.openapi;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.alarm.AlarmService;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.org.OrgReferenceCheck;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 开放接口的装配：令牌拦截器挂在 /open/v1/**，接口文档里登记令牌的认证方式，令牌对组织的引用检查，
 * 报警查询接到平台的报警模块。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.PLATFORM)
@EnableConfigurationProperties(IntegrationProperties.class)
class OpenApiWebConfiguration {

    static final String OPEN_TOKEN = "open-token";

    @Bean
    WebMvcConfigurer openApiInterceptorConfigurer(OpenTokenService tokens) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(new OpenApiInterceptor(tokens)).addPathPatterns("/open/v1/**");
            }
        };
    }

    @Bean
    GlobalOpenApiCustomizer openTokenSecurityScheme() {
        return api -> {
            if (api.getComponents() != null) {
                api.getComponents().addSecuritySchemes(OPEN_TOKEN, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer")
                        .description("开放令牌（eho_ 开头），在后台「开放接口」里创建；也可以放在 X-Api-Token 头"));
            }
        };
    }

    @Bean
    OrgReferenceCheck openTokenOrgReference(OpenTokenService tokens) {
        return new OrgReferenceCheck() {
            @Override
            public String label() {
                return Messages.get("openapi.entity.token");
            }

            @Override
            public boolean referenced(long orgId) {
                return tokens.referencesOrg(orgId);
            }
        };
    }

    /** 开放接口查报警：用平台的报警列表，数据范围按令牌放进安全上下文的组织过滤（和后台列表同一套）。 */
    @Bean
    OpenAlarmSource openAlarmSource(ObjectProvider<AlarmService> alarms) {
        return (status, begin, end, page, size) -> alarms.getObject()
                .page(status, null, null, null, null, begin, end, PageQuery.of(page, size));
    }
}
