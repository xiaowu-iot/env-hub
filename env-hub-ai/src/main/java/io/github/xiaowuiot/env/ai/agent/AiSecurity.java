package io.github.xiaowuiot.env.ai.agent;

import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.AuthorityCache;
import io.github.xiaowuiot.env.platform.security.PlatformAuthentication;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 身份传递：工具必须在调用者的身份下执行（权限点、数据范围都读 SecurityContext）。
 * <ul>
 *   <li>对话在虚拟线程里跑，SecurityContext 和语言都是线程局部的，要显式带过去</li>
 *   <li>MCP 请求没有登录态，按密钥临时建一个认证对象，执行完恢复</li>
 * </ul>
 */
public final class AiSecurity {

    private AiSecurity() {
    }

    /** 在新的虚拟线程里以当前身份、当前语言执行。 */
    public static Thread startVirtual(String name, Runnable task) {
        SecurityContext context = SecurityContextHolder.getContext();
        Locale locale = LocaleContextHolder.getLocale();
        return Thread.ofVirtual().name(name).start(() -> {
            SecurityContextHolder.setContext(context);
            LocaleContextHolder.setLocale(locale);
            try {
                task.run();
            } finally {
                SecurityContextHolder.clearContext();
                LocaleContextHolder.resetLocaleContext();
            }
        });
    }

    public static <T> T runAs(Authentication authentication, Supplier<T> task) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        try {
            return task.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    /**
     * 按用户 ID 构造认证对象，权限取自平台的权限缓存（角色改了、账号停用了都能及时生效）。账号不存在或已停用返回空。
     */
    public static Optional<PlatformAuthentication> authenticate(AuthorityCache authorities, long userId) {
        return authorities.get(userId).filter(AuthorityCache.UserAuthority::enabled).map(u -> new PlatformAuthentication(
                new AuthPrincipal(u.userId(), u.username(), u.displayName(), u.orgId(), u.superAdmin(), 0L),
                null, u.authorities()));
    }
}
