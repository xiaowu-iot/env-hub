package io.github.xiaowuiot.env.ai.agent.action;

import io.github.xiaowuiot.env.ai.agent.ToolSource;
import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 待确认动作：AI 想做的写操作（下发命令、确认或关闭报警……），人确认后才执行。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_ai_pending_action")
public class PendingAction extends BaseEntity {

    public enum Status {
        PENDING,
        /** 已确认、正在执行（防止重复确认） */
        EXECUTING,
        SUCCEEDED,
        FAILED,
        REJECTED,
        EXPIRED
    }

    private String tool;
    private String title;
    private String detail;
    /** 执行参数 JSON */
    private String payload;
    /** 生成时工具要求的权限点，确认时再查一次 */
    private String permission;
    @Enumerated(EnumType.STRING)
    private Status status = Status.PENDING;
    @Enumerated(EnumType.STRING)
    private ToolSource source;
    /** 发起人；后台任务生成的为空，由有 ai:manage 的人处理 */
    private Long userId;
    private String username;
    private Long conversationId;
    /** 业务去重键（如 patrol:finding:123），同一件事不重复生成 */
    private String refKey;
    private Instant expiresAt;
    private String decidedBy;
    private Instant decidedAt;
    private Boolean success;
    /** 执行结果 JSON */
    private String result;
}
