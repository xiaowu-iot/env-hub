package io.github.xiaowuiot.env.ai.agent.chat;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 平台助手会话，只有本人能看。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_ai_conversation")
public class AiConversation extends BaseEntity {

    private long userId;
    private String title;
    private int messageCount;
    private long inputTokens;
    private long outputTokens;
    private Instant lastActiveAt;
}
