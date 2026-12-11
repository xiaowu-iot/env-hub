package io.github.xiaowuiot.env.ai.web;

import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolRegistry;
import io.github.xiaowuiot.env.ai.agent.ToolSource;
import io.github.xiaowuiot.env.ai.mcp.McpServer;
import io.github.xiaowuiot.env.ai.model.ChatProtocol;
import io.github.xiaowuiot.env.ai.setting.ModelProfileService;
import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * AI 功能状态：前端据此决定显示哪些入口。总开关关闭时也能访问（不经过总开关拦截）。
 */
@Tag(name = "AI 状态")
@RestController
@RequestMapping("/api/v1/ai")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AiStatusController {

    private final AiProperties props;
    private final ModelProfileService models;
    private final ToolRegistry registry;

    /**
     * @param enabled         总开关
     * @param modelConfigured 有可用的模型（开关关着时为 false）
     * @param defaultModel    当前生效的默认模型，没有为空
     * @param mcpEnabled      MCP Server 可用
     * @param tools           当前用户在平台助手里能用的工具
     */
    public record Status(boolean enabled, boolean modelConfigured, DefaultModel defaultModel, boolean mcpEnabled,
                         String mcpVersion, List<ToolInfo> tools) {
    }

    public record DefaultModel(long id, String name, ChatProtocol provider, String model) {
    }

    public record ToolInfo(String name, String description, boolean readOnly, String permission) {
    }

    @Operation(summary = "AI 功能状态（登录即可）")
    @GetMapping("/status")
    public ApiResponse<Status> status() {
        boolean enabled = props.isEnabled();
        DefaultModel model = enabled ? models.current().map(m -> new DefaultModel(m.id(), m.name(), m.provider(),
                m.model())).orElse(null) : null;
        List<ToolInfo> tools = enabled ? registry.usable(ToolContext.current(ToolSource.AGENT, null, true)).stream()
                .map(AiStatusController::info).toList() : List.of();
        return ApiResponse.ok(new Status(enabled, model != null, model, enabled && props.getMcp().isEnabled(),
                McpServer.LATEST_VERSION, tools));
    }

    private static ToolInfo info(AgentTool t) {
        return new ToolInfo(t.name(), ToolRegistry.description(t), t.readOnly(), t.permission());
    }
}
