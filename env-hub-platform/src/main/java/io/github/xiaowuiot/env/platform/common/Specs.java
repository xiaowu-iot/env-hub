package io.github.xiaowuiot.env.platform.common;

import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;

/**
 * 动态查询条件。参数为空时返回不限条件，调用方直接 {@code and} 拼起来，不用写一堆 if。
 */
public final class Specs {

    private Specs() {
    }

    public static <T> Specification<T> eq(String attribute, Object value) {
        if (value == null || value instanceof String s && s.isBlank()) {
            return Specification.unrestricted();
        }
        return (root, q, cb) -> cb.equal(root.get(attribute), value);
    }

    public static <T> Specification<T> in(String attribute, Collection<?> values) {
        if (values == null) {
            return Specification.unrestricted();
        }
        return (root, q, cb) -> values.isEmpty() ? cb.disjunction() : root.get(attribute).in(values);
    }

    public static <T> Specification<T> isNull(String attribute, Boolean isNull) {
        if (isNull == null) {
            return Specification.unrestricted();
        }
        return (root, q, cb) -> isNull ? cb.isNull(root.get(attribute)) : cb.isNotNull(root.get(attribute));
    }

    /** 关键字在任一属性里模糊匹配（不区分大小写）。 */
    public static <T> Specification<T> keyword(String keyword, String... attributes) {
        if (keyword == null || keyword.isBlank()) {
            return Specification.unrestricted();
        }
        String pattern = "%" + escape(keyword.trim().toLowerCase(Locale.ROOT)) + "%";
        return (root, q, cb) -> cb.or(Arrays.stream(attributes)
                .map(a -> cb.like(cb.lower(root.get(a)), pattern, '\\'))
                .toArray(Predicate[]::new));
    }

    public static <T> Specification<T> between(String attribute, Instant from, Instant to) {
        return (root, q, cb) -> {
            if (from != null && to != null) {
                return cb.between(root.get(attribute), from, to);
            }
            if (from != null) {
                return cb.greaterThanOrEqualTo(root.get(attribute), from);
            }
            return to != null ? cb.lessThanOrEqualTo(root.get(attribute), to) : null;
        };
    }

    /** 键集分页：只取 id 大于游标的，导出大表时不用 offset 越翻越慢。 */
    public static <T> Specification<T> idAfter(long cursor) {
        return (root, q, cb) -> cb.greaterThan(root.get("id"), cursor);
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
