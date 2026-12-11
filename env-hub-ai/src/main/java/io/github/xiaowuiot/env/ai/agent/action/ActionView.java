package io.github.xiaowuiot.env.ai.agent.action;

import io.github.xiaowuiot.env.ai.agent.ToolSource;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Set;

/**
 * 待确认动作的接口视图（也是对话里确认卡片的内容）。
 *
 * @param title          一句话说明要做什么
 * @param payload        执行参数（确认前可以看清楚到底要做什么）
 * @param editableFields 确认时允许修改的字段
 * @param status         PENDING / EXECUTING / SUCCEEDED / FAILED / REJECTED / EXPIRED
 * @param source         AGENT 平台助手 / MCP / PATROL / ASSIST
 * @param result         执行结果 {message, data}，拒绝时 {message}
 */
public record ActionView(Long id, String tool, String title, String detail, JsonNode payload, Set<String> editableFields,
                         String permission, PendingAction.Status status, ToolSource source, Long userId, String username,
                         Long conversationId, String refKey, Instant expiresAt, String decidedBy, Instant decidedAt,
                         Boolean success, JsonNode result, Instant createdAt) {
}
