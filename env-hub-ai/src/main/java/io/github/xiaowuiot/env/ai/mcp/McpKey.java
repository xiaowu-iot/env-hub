package io.github.xiaowuiot.env.ai.mcp;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * MCP 访问密钥：只存 SHA-256 哈希，明文只在创建时返回一次。
 * <p>
 * 密钥绑定一个组织（数据范围是这个组织及下级，空表示全部，只有超级管理员能建），能用哪些工具看创建人的权限点：
 * 密钥的能力不会超过创建人；创建人停用了，密钥也就用不了。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_ai_mcp_key")
public class McpKey extends BaseEntity {

    private String name;
    /** 明文的开头几位，列表里用来认出是哪把密钥 */
    private String keyPrefix;
    private String keyHash;
    private Long orgId;
    /** 允许使用写工具（只会生成待确认动作，仍需在平台里确认） */
    private boolean allowWrite;
    /** 创建人：工具按他的权限点执行，写工具生成的待确认动作也归他确认 */
    private long userId;
    private String createdBy;
    private Instant expiresAt;
    private Instant lastUsedAt;
}
