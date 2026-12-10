package io.github.xiaowuiot.env.platform.common;

import jakarta.persistence.criteria.CriteriaBuilder;
import org.springframework.data.jpa.domain.Specification;

import java.util.Collection;
import java.util.Set;

/**
 * 当前用户的数据范围：能看到哪些组织的数据。超级管理员和后台任务不受限制。
 * <p>
 * 列表查询统一用 {@link #spec(String)} 拼到条件里，内存里过滤（WebSocket、影子）用 {@link #allows(Long)}。
 *
 * @param unrestricted 不受限
 * @param orgIds       可见组织（本组织及全部下级）
 */
public record DataScope(boolean unrestricted, Set<Long> orgIds) {

    public static final DataScope ALL = new DataScope(true, Set.of());

    public DataScope {
        orgIds = Set.copyOf(orgIds);
    }

    public static DataScope of(Collection<Long> orgIds) {
        return new DataScope(false, Set.copyOf(orgIds));
    }

    /** 组织为空的数据（未登记的数采仪）只有不受限的用户能看。 */
    public boolean allows(Long orgId) {
        return unrestricted || orgId != null && orgIds.contains(orgId);
    }

    /** 实体上表示所属组织的属性，比如 {@code orgId}。 */
    public <T> Specification<T> spec(String orgAttribute) {
        if (unrestricted) {
            return Specification.unrestricted();
        }
        return (root, query, cb) -> orgIds.isEmpty() ? never(cb) : root.get(orgAttribute).in(orgIds);
    }

    private static jakarta.persistence.criteria.Predicate never(CriteriaBuilder cb) {
        return cb.disjunction();
    }
}
