package io.github.xiaowuiot.env.ai.web;

import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 功能状态：前端据此决定显示哪些入口。总开关关闭时也能访问。
 */
@Tag(name = "AI 状态")
@RestController
@RequestMapping("/api/v1/ai")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AiStatusController {

    private final AiProperties props;

    /**
     * @param enabled   总开关
     * @param chatReady 对话模型可用（模型网关接入后按模型档案判断，目前总是 false）
     */
    public record Status(boolean enabled, boolean chatReady) {
    }

    @Operation(summary = "AI 功能状态（登录即可）")
    @GetMapping("/status")
    public ApiResponse<Status> status() {
        return ApiResponse.ok(new Status(props.isEnabled(), false));
    }
}
