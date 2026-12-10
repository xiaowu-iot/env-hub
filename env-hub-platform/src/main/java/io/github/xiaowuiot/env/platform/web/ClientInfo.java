package io.github.xiaowuiot.env.platform.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Optional;

/**
 * 请求方信息（登录日志、审计用）。
 * <p>
 * IP 取 {@code getRemoteAddr()}：部署在反向代理后面时，配置 {@code server.forward-headers-strategy=framework}
 * 由 Spring 按受信任的代理还原真实地址；这里不自己读 X-Forwarded-For，避免被伪造。
 */
public record ClientInfo(String ip, String userAgent) {

    private static final int MAX_UA = 255;

    public static final ClientInfo NONE = new ClientInfo(null, null);

    public static ClientInfo of(HttpServletRequest request) {
        String ua = request.getHeader("User-Agent");
        return new ClientInfo(request.getRemoteAddr(), ua == null ? null : ua.substring(0, Math.min(ua.length(), MAX_UA)));
    }

    /** 当前线程上的请求，不在 Web 请求里时为 {@link #NONE}。 */
    public static ClientInfo current() {
        return currentRequest().map(ClientInfo::of).orElse(NONE);
    }

    public static Optional<HttpServletRequest> currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                ? Optional.of(attrs.getRequest()) : Optional.empty();
    }
}
