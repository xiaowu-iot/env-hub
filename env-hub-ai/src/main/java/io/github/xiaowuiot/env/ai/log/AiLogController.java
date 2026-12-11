package io.github.xiaowuiot.env.ai.log;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * 模型调用日志、工具调用日志（平台助手、MCP 每一步都在这里）。
 */
@Tag(name = "AI 日志")
@RestController
@RequestMapping("/api/v1/ai")
@ConditionalOnHubRole(HubRole.PLATFORM)
@PreAuthorize("hasAuthority('ai:manage')")
@RequiredArgsConstructor
public class AiLogController {

    private final AiCallLogRepository calls;
    private final AiToolLogRepository tools;

    public record CallLogView(long id, String purpose, Long modelId, String provider, String model, Long userId,
                              boolean streamed, boolean success, long durationMs, int inputTokens, int outputTokens,
                              String error, Instant occurredAt) {
    }

    public record ToolLogView(long id, String source, Long conversationId, Long userId, String username, String tool,
                              String arguments, String outcome, String summary, long durationMs, Instant occurredAt) {
    }

    @Operation(summary = "模型调用日志", description = "purpose：AGENT / EXPLAIN / DIAGNOSE / ANOMALY / PATROL / TEST；"
            + "begin、end 按调用时间（ISO-8601）")
    @GetMapping("/call-logs")
    public ApiResponse<PageResult<CallLogView>> callLogs(@RequestParam(required = false) String purpose,
                                                         @RequestParam(required = false) Boolean success,
                                                         @RequestParam(required = false) Instant begin,
                                                         @RequestParam(required = false) Instant end, PageQuery page) {
        Specification<AiCallLog> spec = Specification.<AiCallLog>unrestricted()
                .and(Specs.eq("purpose", purpose)).and(Specs.eq("success", success))
                .and(Specs.between("occurredAt", begin, end));
        return ApiResponse.ok(PageQuery.result(calls.findAll(spec, page.pageable(Sort.by(Sort.Direction.DESC, "occurredAt"))),
                l -> new CallLogView(l.getId(), l.getPurpose(), l.getModelId(), l.getProvider(), l.getModel(),
                        l.getUserId(), l.isStreamed(), l.isSuccess(), l.getDurationMs(), l.getInputTokens(),
                        l.getOutputTokens(), l.getError(), l.getOccurredAt())));
    }

    @Operation(summary = "工具调用日志", description = "source：AGENT 平台助手 / MCP / PATROL / ASSIST；参数已打码")
    @GetMapping("/tool-logs")
    public ApiResponse<PageResult<ToolLogView>> toolLogs(@RequestParam(required = false) String source,
                                                         @RequestParam(required = false) String tool,
                                                         @RequestParam(required = false) Long userId,
                                                         @RequestParam(required = false) Instant begin,
                                                         @RequestParam(required = false) Instant end, PageQuery page) {
        Specification<AiToolLog> spec = Specification.<AiToolLog>unrestricted()
                .and(Specs.eq("source", source)).and(Specs.eq("tool", tool)).and(Specs.eq("userId", userId))
                .and(Specs.between("occurredAt", begin, end));
        return ApiResponse.ok(PageQuery.result(tools.findAll(spec, page.pageable(Sort.by(Sort.Direction.DESC, "occurredAt"))),
                l -> new ToolLogView(l.getId(), l.getSource(), l.getConversationId(), l.getUserId(), l.getUsername(),
                        l.getTool(), l.getArguments(), l.getOutcome(), l.getSummary(), l.getDurationMs(),
                        l.getOccurredAt())));
    }
}
