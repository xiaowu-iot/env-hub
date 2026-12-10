package io.github.xiaowuiot.env.integration.openapi;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.IntegrationError;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;

/**
 * {@code /open/v1/**} 的令牌校验（安全过滤链对 /open 放行、也不解析 Authorization 头）。
 * <p>
 * 令牌放在 {@code Authorization: Bearer eho_...} 或 {@code X-Api-Token} 头里。通过后以令牌身份放进 SecurityContext，
 * 下游的数据权限（只能看令牌组织及下级的站点）、命令记录、审计都按这个身份走；请求结束恢复原来的上下文。
 */
public class OpenApiInterceptor implements HandlerInterceptor {

    public static final String CLIENT = OpenApiInterceptor.class.getName() + ".CLIENT";
    private static final String PREVIOUS = OpenApiInterceptor.class.getName() + ".PREVIOUS";
    private static final String BEARER = "Bearer ";

    private final OpenTokenService tokens;

    public OpenApiInterceptor(OpenTokenService tokens) {
        this.tokens = tokens;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }
        OpenClient client = tokens.authenticate(token(request), request.getRemoteAddr());
        request.setAttribute(CLIENT, client);
        request.setAttribute(PREVIOUS, SecurityContextHolder.getContext());
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        List<SimpleGrantedAuthority> authorities = client.canSendCommand()
                ? List.of(new SimpleGrantedAuthority("open:read"), new SimpleGrantedAuthority("open:command"))
                : List.of(new SimpleGrantedAuthority("open:read"));
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(client.principal(), null, authorities));
        SecurityContextHolder.setContext(ctx);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        if (request.getAttribute(PREVIOUS) instanceof SecurityContext previous) {
            SecurityContextHolder.setContext(previous);
        } else {
            SecurityContextHolder.clearContext();
        }
    }

    /** 当前请求的令牌信息（控制器里取）。 */
    public static OpenClient client(HttpServletRequest request) {
        if (request.getAttribute(CLIENT) instanceof OpenClient c) {
            return c;
        }
        throw new BizException(IntegrationError.OPEN_TOKEN_MISSING);
    }

    private static String token(HttpServletRequest request) {
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (auth != null && auth.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return auth.substring(BEARER.length()).trim();
        }
        return request.getHeader("X-Api-Token");
    }
}
