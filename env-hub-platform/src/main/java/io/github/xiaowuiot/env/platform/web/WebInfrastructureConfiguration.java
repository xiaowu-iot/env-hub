package io.github.xiaowuiot.env.platform.web;

import java.util.Locale;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

import java.time.Duration;
import java.util.List;

/**
 * 全工程共用的 Web 基础设施：Jackson、跨域、OpenAPI、单页应用回退。不区分角色，接入、互联节点同样需要。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PlatformProperties.class)
public class WebInfrastructureConfiguration {

    public static final String BEARER = "bearer-jwt";

    /**
     * Jackson 3：
     * <ul>
     *   <li>雪花 ID 超过 JS 安全整数（2^53），超出范围的 long 输出成字符串，计数之类的小数字仍是数字</li>
     *   <li>前端多传字段不报错，便于前后端分别升级</li>
     * </ul>
     */
    @Bean
    JsonMapperBuilderCustomizer envHubJsonCustomizer() {
        SimpleModule module = new SimpleModule("env-hub-safe-long");
        module.addSerializer(Long.class, SafeLongSerializer.INSTANCE);
        module.addSerializer(Long.TYPE, SafeLongSerializer.INSTANCE);
        return builder -> builder
                .addModule(module)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    /**
     * 请求语言：按 Accept-Language 在中文、英文里选；没带这个头（或不是这两种语言）时用平台默认语言 eh.locale，
     * 不能落到服务器操作系统的语言。Bean 名必须是 localeResolver，DispatcherServlet 才会用它。
     */
    @Bean(DispatcherServlet.LOCALE_RESOLVER_BEAN_NAME)
    @ConditionalOnMissingBean(name = DispatcherServlet.LOCALE_RESOLVER_BEAN_NAME)
    LocaleResolver localeResolver() {
        AcceptHeaderLocaleResolver resolver = new AcceptHeaderLocaleResolver() {
            @Override
            public Locale getDefaultLocale() {
                return Messages.defaultLocale();
            }
        };
        resolver.setSupportedLocales(List.of(Messages.CHINESE, Messages.ENGLISH));
        return resolver;
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(PlatformProperties props) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOriginPatterns(props.getWeb().getCorsAllowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("*"));
        cors.setExposedHeaders(List.of("Content-Disposition"));
        cors.setAllowCredentials(true);
        cors.setMaxAge(Duration.ofHours(1));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        for (String path : List.of("/api/**", "/open/**", "/ws/**", "/mcp/**")) {
            source.registerCorsConfiguration(path, cors);
        }
        return source;
    }

    @Bean
    OpenAPI envHubOpenApi() {
        return new OpenAPI()
                .info(new Info().title("env-hub 接口").version("v1")
                        .description("HJ 212 环境监测设备平台：台账、监测数据、命令、报警、数据转发与推送")
                        .license(new License().name("Apache-2.0").url("https://www.apache.org/licenses/LICENSE-2.0")))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")
                        .description("调用 /api/v1/auth/login 拿到 accessToken")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }

    @Bean
    GroupedOpenApi platformApiGroup() {
        return GroupedOpenApi.builder().group("platform").displayName("后台接口").pathsToMatch("/api/v1/**").build();
    }

    @Bean
    GroupedOpenApi openApiGroup() {
        return GroupedOpenApi.builder().group("open").displayName("开放接口").pathsToMatch("/open/**").build();
    }

    /** 排在 Spring Boot 默认静态资源配置之前，接管 {@code /**}，加上单页应用回退。 */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    WebMvcConfigurer spaResourceConfigurer() {
        return new WebMvcConfigurer() {
            @Override
            public void addResourceHandlers(ResourceHandlerRegistry registry) {
                registry.addResourceHandler("/**")
                        .addResourceLocations("classpath:/static/")
                        .resourceChain(true)
                        .addResolver(new SpaFallbackResourceResolver());
            }
        };
    }

    /** 绝对值超过 2^53-1 的 long 写成字符串，避免浏览器端精度丢失。 */
    static final class SafeLongSerializer extends StdSerializer<Long> {

        static final SafeLongSerializer INSTANCE = new SafeLongSerializer();
        private static final long MAX_SAFE = (1L << 53) - 1;

        private SafeLongSerializer() {
            super(Long.class);
        }

        @Override
        public void serialize(Long value, JsonGenerator gen, SerializationContext ctxt) {
            if (value >= -MAX_SAFE && value <= MAX_SAFE) {
                gen.writeNumber(value);
            } else {
                gen.writeString(Long.toString(value));
            }
        }
    }
}
