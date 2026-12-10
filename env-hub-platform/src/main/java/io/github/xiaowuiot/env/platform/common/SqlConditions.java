package io.github.xiaowuiot.env.platform.common;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 手写 SQL（GROUP BY 统计、报表）的条件拼装：参数一律走占位符，空值自动跳过，数据权限一行带上。
 */
public final class SqlConditions {

    private final List<String> conditions = new ArrayList<>();
    private final List<Object> args = new ArrayList<>();

    public SqlConditions scope(DataScope scope, String orgColumn) {
        if (!scope.unrestricted()) {
            in(orgColumn, scope.orgIds());
        }
        return this;
    }

    public SqlConditions eq(String column, Object value) {
        if (value != null) {
            conditions.add(column + " = ?");
            args.add(value);
        }
        return this;
    }

    /** 集合为空表示什么都不匹配（而不是不限）。 */
    public SqlConditions in(String column, Collection<?> values) {
        if (values == null) {
            return this;
        }
        if (values.isEmpty()) {
            conditions.add("1 = 0");
        } else {
            conditions.add(column + " IN (" + String.join(", ", Collections.nCopies(values.size(), "?")) + ")");
            args.addAll(values);
        }
        return this;
    }

    public SqlConditions raw(String condition, Object... values) {
        conditions.add(condition);
        args.addAll(List.of(values));
        return this;
    }

    public String where() {
        return conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
    }

    public Object[] args() {
        return args.toArray();
    }

    /** 追加分页参数后的参数数组。 */
    public Object[] args(Object... extra) {
        List<Object> all = new ArrayList<>(args);
        all.addAll(List.of(extra));
        return all.toArray();
    }
}
