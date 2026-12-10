package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 一次登录。刷新令牌只存哈希；每次刷新都轮换（旧的作废），旧哈希留在 {@code previousHash}，
 * 旧令牌再被拿来用说明可能被盗，直接吊销整个会话。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_auth_session")
public class AuthSession extends BaseEntity {

    private Long userId;
    private String refreshHash;
    private String previousHash;
    private Instant expiresAt;
    private Instant revokedAt;
    private String revokeReason;
    private String ip;
    private String userAgent;
    private Instant lastUsedAt;

    public boolean activeAt(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }

    public void revoke(String reason, Instant now) {
        if (revokedAt == null) {
            revokedAt = now;
            revokeReason = reason;
        }
    }
}
