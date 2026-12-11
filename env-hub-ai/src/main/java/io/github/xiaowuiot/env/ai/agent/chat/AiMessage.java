package io.github.xiaowuiot.env.ai.agent.chat;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 会话里的一条消息：用户、助手（含工具调用和模型原样返回的内容）、工具结果。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_ai_message")
public class AiMessage extends BaseEntity {

    public enum Role {USER, ASSISTANT, TOOL}

    private long conversationId;
    private int seq;
    @Enumerated(EnumType.STRING)
    private Role role;
    private String content;
    /** 用户消息前面附加的上下文（当前时间、用户），回放历史时原样拼回，保证每次发给模型的字节一致 */
    private String contextNote;
    /** 助手消息的工具调用 JSON：[{id, name, arguments}] */
    private String toolCalls;
    private String toolCallId;
    private String toolName;
    @Column(name = "is_error")
    private boolean error;
    private String nativeProtocol;
    private String nativeContent;
    private Long actionId;
}
