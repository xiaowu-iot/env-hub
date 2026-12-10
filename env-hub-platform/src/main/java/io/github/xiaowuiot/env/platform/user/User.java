package io.github.xiaowuiot.env.platform.user;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/**
 * 后台用户。{@code superAdmin} 不受数据权限限制、拥有全部权限，只有首次启动建的 admin 是。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_user")
public class User extends BaseEntity {

    private String username;
    private String passwordHash;
    private String displayName;
    private String phone;
    private String email;
    private Long orgId;
    private boolean superAdmin;
    private boolean enabled = true;
    private int failedAttempts;
    private Instant lockedUntil;
    private Instant lastLoginAt;
    private String lastLoginIp;
    private Instant passwordChangedAt;
    private String remark;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "eh_user_role", joinColumns = @JoinColumn(name = "user_id"))
    @Column(name = "role_id")
    private Set<Long> roleIds = new HashSet<>();

    public boolean lockedAt(Instant now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }
}
