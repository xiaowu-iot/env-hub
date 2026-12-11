package io.github.xiaowuiot.env.ai.assist;

import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * AI 辅助接口（报文解读、接入诊断、异常研判）跟随 AI 总开关：关着时回「未启用」。
 * 没配模型不算关：规则结论照常给。运维值守不走这里，有自己的开关。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AssistGate {

    private final AiProperties props;

    public void requireEnabled() {
        if (!props.isEnabled()) {
            throw BizException.i18n(CommonError.UNAVAILABLE, "ai.disabled");
        }
    }
}
