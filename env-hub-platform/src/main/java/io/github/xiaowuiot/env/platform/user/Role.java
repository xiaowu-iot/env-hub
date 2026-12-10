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

import java.util.HashSet;
import java.util.Set;

/**
 * 角色：一组权限点。内置角色（管理员、监控员）不能删除。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_role")
public class Role extends BaseEntity {

    public static final long ADMIN_ID = 1L;
    public static final long MONITOR_ID = 2L;

    private String code;
    private String name;
    private boolean builtin;
    private String remark;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "eh_role_permission", joinColumns = @JoinColumn(name = "role_id"))
    @Column(name = "permission_code")
    private Set<String> permissions = new HashSet<>();
}
