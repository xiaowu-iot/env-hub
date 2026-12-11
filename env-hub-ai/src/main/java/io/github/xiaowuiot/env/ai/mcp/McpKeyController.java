package io.github.xiaowuiot.env.ai.mcp;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * MCP 访问密钥管理。外部 Agent 用 {@code Authorization: Bearer ehm_...} 访问 {@code POST /mcp}。
 */
@Tag(name = "AI MCP 密钥")
@RestController
@RequestMapping("/api/v1/ai/mcp-keys")
@ConditionalOnHubRole(HubRole.PLATFORM)
@PreAuthorize("hasAuthority('mcp:manage')")
@RequiredArgsConstructor
public class McpKeyController {

    private final McpKeyService service;

    @Operation(summary = "密钥列表", description = "当前用户数据范围内的（超级管理员看全部）")
    @GetMapping
    public ApiResponse<List<McpKeyService.KeyView>> list() {
        return ApiResponse.ok(service.list());
    }

    @Operation(summary = "新建密钥", description = "返回 {key, info}，key 是明文，只返回这一次；orgId 为空表示全部组织，"
            + "只有超级管理员能建；工具按创建人的权限点执行，allowWrite 时写工具也只生成待确认动作")
    @Audited(module = "ai", action = "新建 MCP 密钥", target = "#form.name")
    @PostMapping
    public ApiResponse<McpKeyService.CreatedKey> create(@Valid @RequestBody McpKeyService.KeyForm form) {
        return ApiResponse.ok(service.create(form));
    }

    @Operation(summary = "删除密钥", description = "立即失效（集群下其他节点 1 分钟内）")
    @Audited(module = "ai", action = "删除 MCP 密钥", target = "#id")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ApiResponse.ok();
    }
}
