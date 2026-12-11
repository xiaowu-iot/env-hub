package io.github.xiaowuiot.env.ai.agent.chat;

import io.github.xiaowuiot.env.ai.AiError;
import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.ai.Redactor;
import io.github.xiaowuiot.env.ai.agent.action.ActionService;
import io.github.xiaowuiot.env.ai.agent.action.ActionView;
import io.github.xiaowuiot.env.ai.model.ChatMessage;
import io.github.xiaowuiot.env.ai.model.ChatProtocol;
import io.github.xiaowuiot.env.ai.model.ContentPart;
import io.github.xiaowuiot.env.ai.model.NativeContent;
import io.github.xiaowuiot.env.ai.model.TokenUsage;
import io.github.xiaowuiot.env.ai.model.ToolCall;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 会话与消息的存取。只有本人能看自己的会话。历史回放给模型时只取最近若干条，并且从一条用户消息开始（不能从半截工具调用开始）。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class ConversationService {

    /** 原样内容超过这个长度不存（TEXT 列上限），回放时按文字 + 工具调用重建 */
    private static final int MAX_NATIVE = 60_000;
    private static final int MAX_CONTENT = 60_000;

    private final AiConversationRepository conversations;
    private final AiMessageRepository messages;
    private final ActionService actions;
    private final JsonMapper json;
    private final AiProperties props;
    private final Clock clock;

    public record ConversationView(long id, String title, int messageCount, long inputTokens, long outputTokens,
                                   Instant lastActiveAt, Instant createdAt) {
    }

    /**
     * @param role      USER / ASSISTANT / TOOL
     * @param toolCalls 助手消息的工具调用 [{id, name, arguments}]（参数已打码）
     * @param actionId  工具结果生成的待确认动作
     * @param action    待确认动作的当前状态（打开历史会话时还原确认卡片），没有为空
     */
    public record MessageView(long id, int seq, AiMessage.Role role, String content, JsonNode toolCalls,
                              String toolCallId, String toolName, boolean error, Long actionId, ActionView action,
                              Instant createdAt) {
    }

    @Transactional
    public AiConversation start(long userId, String firstMessage) {
        AiConversation c = new AiConversation();
        c.setUserId(userId);
        String title = Redactor.text(firstMessage).strip().replaceAll("\\s+", " ");
        c.setTitle(title.length() > 40 ? title.substring(0, 40) + "…" : title);
        c.setLastActiveAt(clock.instant());
        return conversations.save(c);
    }

    @Transactional(readOnly = true)
    public AiConversation owned(long id, long userId) {
        return conversations.findById(id).filter(c -> c.getUserId() == userId)
                .orElseThrow(() -> new BizException(AiError.CONVERSATION_NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public PageResult<ConversationView> list(long userId, PageQuery page) {
        return PageQuery.result(conversations.findByUserIdOrderByLastActiveAtDesc(userId, page.pageable(
                Sort.unsorted())), ConversationService::view);
    }

    @Transactional(readOnly = true)
    public List<MessageView> messages(long conversationId, long userId) {
        owned(conversationId, userId);
        return messages.findByConversationIdOrderBySeqAsc(conversationId).stream().map(m -> view(m, userId)).toList();
    }

    @Transactional
    public void delete(long conversationId, long userId) {
        AiConversation c = owned(conversationId, userId);
        messages.deleteByConversation(conversationId);
        conversations.delete(c);
    }

    /** 最近的历史，转换成模型消息。 */
    @Transactional(readOnly = true)
    public List<ChatMessage> history(long conversationId) {
        List<AiMessage> recent = new ArrayList<>(messages.findByConversationIdOrderBySeqDesc(conversationId,
                PageRequest.of(0, Math.max(2, props.getAgent().getHistoryMessages()))));
        Collections.reverse(recent);
        int first = 0;
        while (first < recent.size() && recent.get(first).getRole() != AiMessage.Role.USER) {
            first++;
        }
        return recent.subList(first, recent.size()).stream().map(this::toChat).toList();
    }

    /**
     * 一轮结束后保存：用户消息 + 本轮产生的消息，更新统计。
     *
     * @param userText  用户原话（已打码）
     * @param actionIds 工具调用 ID → 生成的待确认动作 ID，记在对应的工具结果上，打开历史会话时据此还原确认卡片
     */
    @Transactional
    public void append(long conversationId, String userText, String contextNote, List<ChatMessage> produced,
                       Map<String, Long> actionIds, TokenUsage usage) {
        AiConversation c = conversations.findById(conversationId)
                .orElseThrow(() -> new BizException(AiError.CONVERSATION_NOT_FOUND));
        int seq = c.getMessageCount();
        List<AiMessage> rows = new ArrayList<>();
        AiMessage user = new AiMessage();
        user.setRole(AiMessage.Role.USER);
        user.setContent(userText);
        user.setContextNote(contextNote);
        rows.add(user);
        for (ChatMessage m : produced) {
            AiMessage row = toRow(m);
            if (m instanceof ChatMessage.ToolResult t) {
                row.setActionId(actionIds.get(t.callId()));
            }
            rows.add(row);
        }
        for (AiMessage row : rows) {
            row.setConversationId(conversationId);
            row.setSeq(seq++);
        }
        messages.saveAll(rows);
        c.setMessageCount(seq);
        c.setInputTokens(c.getInputTokens() + usage.input());
        c.setOutputTokens(c.getOutputTokens() + usage.output());
        c.setLastActiveAt(clock.instant());
        conversations.save(c);
    }

    private AiMessage toRow(ChatMessage m) {
        AiMessage row = new AiMessage();
        switch (m) {
            case ChatMessage.User u -> {
                row.setRole(AiMessage.Role.USER);
                row.setContent(u.parts().stream().filter(ContentPart.Text.class::isInstance)
                        .map(p -> ((ContentPart.Text) p).text()).reduce("", String::concat));
            }
            case ChatMessage.Assistant a -> {
                row.setRole(AiMessage.Role.ASSISTANT);
                row.setContent(cap(a.text()));
                if (!a.toolCalls().isEmpty()) {
                    ArrayNode calls = json.createArrayNode();
                    for (ToolCall c : a.toolCalls()) {
                        calls.addObject().put("id", c.id()).put("name", c.name()).set("arguments", c.arguments());
                    }
                    row.setToolCalls(json.writeValueAsString(calls));
                }
                if (a.nativeContent() != null && a.nativeContent().content() != null) {
                    String raw = json.writeValueAsString(a.nativeContent().content());
                    if (raw.length() <= MAX_NATIVE) {
                        row.setNativeProtocol(a.nativeContent().protocol().name());
                        row.setNativeContent(raw);
                    }
                }
            }
            case ChatMessage.ToolResult t -> {
                row.setRole(AiMessage.Role.TOOL);
                row.setContent(cap(t.content()));
                row.setToolCallId(t.callId());
                row.setToolName(t.name());
                row.setError(t.error());
            }
        }
        return row;
    }

    private ChatMessage toChat(AiMessage m) {
        return switch (m.getRole()) {
            case USER -> ChatMessage.User.text(m.getContextNote() == null ? nz(m.getContent())
                    : m.getContextNote() + "\n" + nz(m.getContent()));
            case ASSISTANT -> {
                List<ToolCall> calls = new ArrayList<>();
                if (m.getToolCalls() != null) {
                    for (JsonNode c : json.readTree(m.getToolCalls())) {
                        calls.add(new ToolCall(c.path("id").asString(""), c.path("name").asString(""),
                                c.path("arguments").isObject() ? c.path("arguments") : json.createObjectNode(), null));
                    }
                }
                NativeContent nc = m.getNativeContent() == null ? null
                        : new NativeContent(ChatProtocol.valueOf(m.getNativeProtocol()), json.readTree(m.getNativeContent()));
                yield new ChatMessage.Assistant(nz(m.getContent()), calls, nc);
            }
            case TOOL -> new ChatMessage.ToolResult(nz(m.getToolCallId()), nz(m.getToolName()), nz(m.getContent()),
                    m.isError());
        };
    }

    private MessageView view(AiMessage m, long userId) {
        return new MessageView(m.getId(), m.getSeq(), m.getRole(), m.getContent(),
                m.getToolCalls() == null ? null : Redactor.tree(json.readTree(m.getToolCalls())), m.getToolCallId(),
                m.getToolName(), m.isError(), m.getActionId(), actions.find(m.getActionId(), userId).orElse(null),
                m.getCreatedAt());
    }

    private static ConversationView view(AiConversation c) {
        return new ConversationView(c.getId(), c.getTitle(), c.getMessageCount(), c.getInputTokens(), c.getOutputTokens(),
                c.getLastActiveAt(), c.getCreatedAt());
    }

    private static String cap(String s) {
        return s == null || s.length() <= MAX_CONTENT ? s : s.substring(0, MAX_CONTENT);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
