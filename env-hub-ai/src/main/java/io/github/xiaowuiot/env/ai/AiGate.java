package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * AI 总开关。拦截 AI 接口（范围见 {@link AiConfiguration}）：关闭时统一返回「未启用」，
 * 不需要每个接口自己判断；后台任务也通过它判断要不要干活。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AiGate implements HandlerInterceptor {

    private final AiProperties props;

    public boolean enabled() {
        return props.isEnabled();
    }

    public void requireEnabled() {
        if (!props.isEnabled()) {
            throw BizException.i18n(AiError.DISABLED, "ai.disabled");
        }
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        requireEnabled();
        return true;
    }
}
