package io.github.xiaowuiot.env.platform.org;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 组织（任意层级）。{@code path} 存从根到自己的 ID 路径，如 {@code /1/23/45/}，
 * 查整棵子树只要一个 {@code LIKE '/1/23/%'}，不用递归。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_org")
public class Organization extends BaseEntity {

    private String name;
    private String code;
    private Long parentId;
    private String path;
    private int sort;
    private String contact;
    private String phone;
    private String remark;

    public static String childPath(String parentPath, long id) {
        return (parentPath == null ? "/" : parentPath) + id + "/";
    }
}
