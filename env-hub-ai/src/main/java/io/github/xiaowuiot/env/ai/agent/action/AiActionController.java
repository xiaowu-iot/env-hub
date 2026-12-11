package io.github.xiaowuiot.env.ai.agent.action;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * 待确认动作：由 AI 发起的写操作，人确认后才执行。普通用户只看得到自己发起的（含自己的 MCP 密钥生成的），
 * 有 ai:manage 的能处理全部。
 */
@Tag(name = "AI 待确认动作")
@RestController
@RequestMapping("/api/v1/ai/actions")
@ConditionalOnHubRole(HubRole.PLATFORM)
@PreAuthorize("hasAuthority('ai:use')")
@RequiredArgsConstructor
public class AiActionController {

    private final ActionService service;

    /**
     * @param overrides 修改的字段（只能改动作声明可编辑的），不改传空
     */
    public record ConfirmForm(JsonNode overrides) {
    }

    public record RejectForm(@Size(max = 255) String reason) {
    }

    @Operation(summary = "待确认动作列表", description = "status：PENDING / EXECUTING / SUCCEEDED / FAILED / REJECTED / "
            + "EXPIRED，不填为全部；新的在前")
    @GetMapping
    public ApiResponse<PageResult<ActionView>> list(@RequestParam(required = false) PendingAction.Status status,
                                                    @RequestParam(required = false) String tool, PageQuery page) {
        return ApiResponse.ok(service.page(status, tool, page));
    }

    @Operation(summary = "动作详情")
    @GetMapping("/{id}")
    public ApiResponse<ActionView> get(@PathVariable long id) {
        return ApiResponse.ok(service.get(id));
    }

    @Operation(summary = "确认并执行", description = "执行前按确认人的身份再查一次权限点和数据范围；执行失败时 status=FAILED，"
            + "result.message 说明原因")
    @Audited(module = "ai", action = "确认 AI 动作", target = "#id")
    @PostMapping("/{id}/confirm")
    public ApiResponse<ActionView> confirm(@PathVariable long id, @RequestBody(required = false) ConfirmForm form) {
        return ApiResponse.ok(service.confirm(id, form == null ? null : form.overrides()));
    }

    @Operation(summary = "拒绝")
    @Audited(module = "ai", action = "拒绝 AI 动作", target = "#id")
    @PostMapping("/{id}/reject")
    public ApiResponse<ActionView> reject(@PathVariable long id, @Valid @RequestBody(required = false) RejectForm form) {
        return ApiResponse.ok(service.reject(id, form == null ? null : form.reason()));
    }
}
