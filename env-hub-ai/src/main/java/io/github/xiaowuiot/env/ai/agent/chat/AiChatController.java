package io.github.xiaowuiot.env.ai.agent.chat;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * 平台助手：对话（SSE）、会话列表和历史。
 */
@Tag(name = "AI 平台助手")
@RestController
@RequestMapping("/api/v1/ai")
@ConditionalOnHubRole(HubRole.PLATFORM)
@PreAuthorize("hasAuthority('ai:use')")
@RequiredArgsConstructor
public class AiChatController {

    private final AgentChatService chat;
    private final ConversationService conversations;

    /**
     * @param conversationId 接着某个会话问；空表示新会话
     */
    public record ChatForm(Long conversationId, @NotBlank @Size(max = 4000) String message) {
    }

    @Operation(summary = "对话（SSE）", description = "事件：start {conversationId, title}；text {step, text} 文字增量；"
            + "tool_call {step, callId, tool, arguments}；tool_result {step, callId, tool, outcome(DATA/ACTION/ERROR), "
            + "summary, actionId, durationMs}；confirm {step, callId, tool, action} 待确认动作卡片；error {code, message}；"
            + "done {conversationId, stop, text, steps, inputTokens, outputTokens} 总是最后一个。"
            + "开流之前的错误（未启用、没配模型、会话不存在或正忙）照常返回 JSON 错误")
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@Valid @RequestBody ChatForm form) {
        return chat.chat(form.conversationId(), form.message().strip());
    }

    @Operation(summary = "我的会话列表", description = "按最近活动倒序")
    @GetMapping("/conversations")
    public ApiResponse<PageResult<ConversationService.ConversationView>> list(PageQuery page) {
        return ApiResponse.ok(conversations.list(SecurityContexts.requirePrincipal().userId(), page));
    }

    @Operation(summary = "会话的消息列表", description = "按顺序；工具结果带 actionId 时附上待确认动作的当前状态 action")
    @GetMapping("/conversations/{id}")
    public ApiResponse<List<ConversationService.MessageView>> messages(@PathVariable long id) {
        return ApiResponse.ok(conversations.messages(id, SecurityContexts.requirePrincipal().userId()));
    }

    @Operation(summary = "删除会话")
    @DeleteMapping("/conversations/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        conversations.delete(id, SecurityContexts.requirePrincipal().userId());
        return ApiResponse.ok();
    }
}
