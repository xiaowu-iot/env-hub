package io.github.xiaowuiot.env.integration.openapi;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 开放接口令牌。明文只在创建时返回一次，库里只存 SHA-256；令牌本身是 256 位随机数，不需要加盐慢哈希。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_open_token")
public class OpenToken extends BaseEntity {

    private String name;
    private String tokenHash;
    private String tokenPrefix;
    /** 可见数据的组织（含下级），空表示全部 */
    private Long orgId;
    @Enumerated(EnumType.STRING)
    private OpenScope scope;
    private Instant expiresAt;
    /** IP 白名单：逗号或换行分隔，支持 CIDR；空表示不限 */
    private String ipWhitelist;
    /** 每分钟最多请求数 */
    private int rateLimit;
    private boolean enabled = true;
    private Instant lastUsedAt;
    private String lastUsedIp;
    private String createdBy;
    private String remark;
}
