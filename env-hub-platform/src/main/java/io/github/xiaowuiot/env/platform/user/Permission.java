package io.github.xiaowuiot.env.platform.user;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 权限点，如 {@code vehicle:manage}。由初始化脚本写入，页面只读。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_permission")
public class Permission extends BaseEntity {

    private String code;
    private String name;
    private String module;
    private int sort;
}
