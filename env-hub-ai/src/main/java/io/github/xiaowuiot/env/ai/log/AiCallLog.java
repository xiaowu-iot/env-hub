package io.github.xiaowuiot.env.ai.log;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 一次模型调用的日志：用途、模型、耗时、token、成败。不记 key，也不记提示词和回答全文（里面有业务数据）。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_ai_call_log")
public class AiCallLog extends BaseEntity {

    private String purpose;
    private Long modelId;
    private String provider;
    private String model;
    private Long userId;
    private boolean streamed;
    private boolean success;
    private long durationMs;
    private int inputTokens;
    private int outputTokens;
    private String error;
    private Instant occurredAt;
}
