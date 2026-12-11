package io.github.xiaowuiot.env.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 没启用平台角色的节点（只跑接入、互联）：不做用户登录，由前置网关负责；开放接口自己校验令牌。
 * 没有这个兜底，Spring Boot 会给所有路径加上随机密码的 Basic 认证。
 * <p>
 * 这种节点上没有用户和权限点，而 {@code /api/**} 下的接口（接入层的管理接口能登记设备和密钥、赋码、下发命令；
 * 互联角色的转发、推送管理接口能改上级平台的地址、密码和密钥）都很敏感，所以一律要带内部令牌：
 * 请求头 {@value #TOKEN_HEADER} 等于配置 {@code eh.access.admin-token}。没配令牌时这些接口一律 403，启动时打 WARN。
 * 监控端点（health 除外）和接口文档同样要令牌；令牌短于 {@value #MIN_TOKEN_LENGTH} 个字符启动时打 WARN。
 * 开放接口 {@code /open/v1/**} 不受影响，它自己校验开放令牌。
 * <p>
 * 启用了平台角色时 {@code SecurityConfiguration} 已经定义了过滤链（走登录和权限点），这里的条件不满足，不会装配。
 */
@AutoConfiguration(before = {ServletWebSecurityAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(SecurityFilterChain.class)
public class NonPlatformSecurityAutoConfiguration {

    /** 接入管理接口的内部令牌请求头。 */
    public static final String TOKEN_HEADER = "X-Admin-Token";
    /** 内部令牌的配置项。 */
    public static final String TOKEN_PROPERTY = "eh.access.admin-token";

    /** 内部令牌短于这个长度时启动打 WARN。 */
    static final int MIN_TOKEN_LENGTH = 32;

    private static final Logger log = LoggerFactory.getLogger(NonPlatformSecurityAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    SecurityFilterChain nonPlatformSecurityFilterChain(HttpSecurity http, Environment env) throws Exception {
        String token = env.getProperty(TOKEN_PROPERTY);
        if (token == null || token.isBlank()) {
            log.warn("没有启用平台角色，也没有配置 {}：管理接口 /api/**、监控 /actuator/**（health 除外）、接口文档全部拒绝",
                    TOKEN_PROPERTY);
        } else if (token.trim().length() < MIN_TOKEN_LENGTH) {
            log.warn("{} 太短（少于 {} 个字符），容易被猜出来，建议换成足够长的随机串", TOKEN_PROPERTY, MIN_TOKEN_LENGTH);
        }
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new AdminTokenFilter(token), AuthorizationFilter.class)
                .authorizeHttpRequests(a -> a.anyRequest().permitAll())
                .build();
    }

    /** 占位，避免 Spring Boot 生成随机密码的内存用户。 */
    @Bean
    @ConditionalOnMissingBean({UserDetailsService.class, JwtDecoder.class})
    InMemoryUserDetailsManager noUsers() {
        return new InMemoryUserDetailsManager();
    }

    /**
     * {@code /api/**}、{@code /actuator/**}（health 除外，给负载均衡探活）、接口文档（{@code /v3/api-docs}、
     * {@code /swagger-ui}）校验内部令牌：没配令牌 403，令牌不对 401。监控指标里有连接数、接口路径、JVM 和连接池信息，
     * 接口文档列出全部管理接口，都不该对外裸露。
     */
    static final class AdminTokenFilter extends OncePerRequestFilter {

        private static final String[] PROTECTED = {"/api", "/actuator", "/v3/api-docs", "/swagger-ui",
                "/swagger-ui.html"};
        private static final String HEALTH = "/actuator/health";
        /** 开放接口的文档本来就是给第三方看的，不用内部令牌 */
        private static final String OPEN_DOCS = "/v3/api-docs/open";
        private static final UrlPathHelper PATHS = new UrlPathHelper();

        private final byte[] token;

        AdminTokenFilter(String token) {
            this.token = token == null || token.isBlank() ? null : token.trim().getBytes(StandardCharsets.UTF_8);
        }

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            String path = pathOf(request);
            if (path.equals(HEALTH) || path.startsWith(HEALTH + "/") || path.equals(OPEN_DOCS)) {
                return true;
            }
            for (String p : PROTECTED) {
                if (path.equals(p) || path.startsWith(p + "/")) {
                    return false;
                }
            }
            return true;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (token == null) {
                write(response, HttpServletResponse.SC_FORBIDDEN, "管理接口需要配置 " + TOKEN_PROPERTY);
                return;
            }
            String given = request.getHeader(TOKEN_HEADER);
            if (given == null || !MessageDigest.isEqual(token, given.trim().getBytes(StandardCharsets.UTF_8))) {
                write(response, HttpServletResponse.SC_UNAUTHORIZED, "缺少或错误的 " + TOKEN_HEADER);
                return;
            }
            chain.doFilter(request, response);
        }

        /**
         * 按解码后的路径判断（和 Spring MVC 匹配接口时一致）：原始 URI 里的 {@code %61ccess} 这类编码字符，
         * MVC 解码后照样匹配到接口，只看原始 URI 就会被绕过。大小写也不区分，宁可多拦。
         */
        private static String pathOf(HttpServletRequest request) {
            return PATHS.getPathWithinApplication(request).toLowerCase(Locale.ROOT);
        }

        private static void write(HttpServletResponse resp, int status, String message) throws IOException {
            resp.setStatus(status);
            resp.setContentType(MediaType.APPLICATION_JSON_VALUE);
            resp.setCharacterEncoding("UTF-8");
            String body = "{\"code\":" + status + ",\"message\":\"" + message.replace("\"", "'") + "\",\"data\":null}";
            resp.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        }
    }
}
