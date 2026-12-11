package io.github.xiaowuiot.env.ai.log;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 一次工具调用的日志（Agent、MCP、巡检）：谁、用什么身份、调了什么、参数、结果。
 *
 * 由工具调用的统一入口写入，参数先打码。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_ai_tool_log")
public class AiToolLog extends BaseEntity {

    private String source;
    private Long conversationId;
    private Long userId;
    private String username;
    private String tool;
    private String arguments;
    /** DATA / ACTION / ERROR */
    private String outcome;
    private String summary;
    private long durationMs;
    private Instant occurredAt;
}
